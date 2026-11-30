"""MkDocs hooks for the Vellum docs site.

The pages in docs-site/pages/ are written to read on GitHub too: they link each other relatively, and link out to
the repository's sources, design notes and diagrams by relative path. This hook makes the same files a site without
changing them:

* on_files mounts, at their repository paths, the files a page links that `extra.mount` allows (the wordmark, the
  pre-rendered diagrams), so there is one copy of each, not a site copy that drifts. Only linked files: the site is
  public while the repository is private, so a diagram no page shows is not published. The patterns say where a
  page may take a file from; the links say which files go. build.py fails a build that serves one no page links.
* on_files also serves the documents `extra.pages_from` names (the operator docs in docs/) as site pages, read
  from where they live, so the site and the repository show one text. Each keeps its links: on_page_markdown
  resolves them from the document's own directory in the repository.
* on_page_markdown rewrites each relative link by the repository path it points at: to another page, a served
  document or a mounted file, it becomes a site-relative link, which MkDocs then validates; anywhere else in the
  repository it becomes a GitHub link. A link to a path that does not exist is left as it is, so the strict build
  reports it.
* A mounted HTML file (a rendered explainer) is a page MkDocs never reads, so its links would go unchecked. The hook
  reads them itself: a relative link to a file the patterns allow is mounted too, and followed in turn; a relative
  link to anything else, or a link to a claude.ai artifact (private to its owner), is a warning, which fails the
  strict build. So an explainer on the site links only what the site serves, or the open web.
* A page written for the site (one in pages/, not a served document) may link a design note or an ADR (docs/design/,
  docs/adr/) only inside a contributors box (`!!! contributors`). Anywhere else is a warning, which fails the strict
  build: those notes are the argued record for people building Vellum, and a new reader sent into one is lost.
  The rendered explainers in docs/design/rendered/ are exempt, being written for readers.
* A page written from design notes rather than quoting them (a Concepts deep dive) names them in its front matter,
  `drawn_from: {<repository path>: <first 16 hex of its SHA-256>}`. A note whose hash no longer matches is a
  warning, which fails the strict build until someone has read the page against the changed note and recorded the
  new hash. This is RenderedTwinsTest's lock, for the site: a second account of a topic is only safe if a change to
  the first one stops the build.
* on_page_content marks every link into the repository (class `vl-repo`, styled as "source") and titles it, so a
  reader knows before clicking that it leaves the site for the source repository, which needs access.
* A code block marked <!-- source: <repository path>#<section> --> must match that section of the file, between its
  "docs:start <section>" and "docs:end <section>" lines, after both are dedented. The sources are compiled and tested
  by the build, so the code a page shows is code that runs. A page keeps its own copy, so it still reads on GitHub;
  a copy that drifts, or a section that is gone, is a warning, which fails the strict build. The number checked
  is logged, and docs-site/build.py, the CI tier, holds it to a floor.

Modelled on ModelForge's tools/docs/hooks.py, which does the same for its site.
"""

import glob
import hashlib
import logging
import os
import posixpath
import re
import textwrap

from mkdocs.structure.files import File

log = logging.getLogger("mkdocs.hooks.vellum")

_HTML_LINK = re.compile(r'(?:href|src)="([^"]+)"')
_MD_LINK = re.compile(r'(\]\()(<?)([^)\s>]+)(>?)((?:\s+"[^"]*")?\))')
_FENCE = re.compile(r'^\s*(```|~~~)')
_SOURCE_BLOCK = re.compile(
    r'^([ \t]*)<!-- source: ([^#\s]+)#([\w-]+) -->[ \t]*\n'
    r'\1(```|~~~)[^\n]*\n(.*?)\n\1\4[ \t]*$', re.MULTILINE | re.DOTALL)
_SECTION_LINE = re.compile(r'docs:(start|end) ([\w-]+)')
# Code-annotation markers a page may add to its copy: // (1)!
_ANNOTATION = re.compile(r'\s*//\s*\(\d+\)!?\s*$')

_state = {}


def on_config(config):
    # The repository the pages sit in: the config's parent, unless VELLUM_DOCS_ROOT names it. build.py sets it to
    # build an injected copy of docs-site/ from a temporary directory, against the real sources and diagrams.
    home = os.path.dirname(os.path.dirname(os.path.abspath(config["config_file_path"])))
    root = os.path.abspath(os.environ.get("VELLUM_DOCS_ROOT") or home)
    _state["root"] = root
    # Where the pages sit relative to that repository, measured from the config's own parent, so a copy built
    # elsewhere still resolves its links as docs-site/pages would.
    _state["pages"] = os.path.relpath(os.path.abspath(config["docs_dir"]), home).replace(os.sep, "/")
    _state["checked"] = 0
    _state["branch"] = config["extra"]["repo_branch"]
    _state["repo_url"] = config["repo_url"].rstrip("/")
    _state["mounted"] = set()
    # Served documents: site path -> repository path, and back.
    _state["source_of"] = dict(config["extra"].get("pages_from", {}) or {})
    _state["site_for"] = {repo: site for site, repo in _state["source_of"].items()}
    return config


def _page_repo_dir(src_uri):
    """The repository directory a page's relative links are written from."""
    served = _state["source_of"].get(src_uri)
    return posixpath.dirname(served if served else _state["pages"] + "/" + src_uri)


def _linked(config):
    """Every repository path a page links, outside code fences, resolved as on_page_markdown resolves it."""
    linked = set()
    docs_dir = os.path.abspath(config["docs_dir"])
    sources = []
    for folder, _, names in os.walk(docs_dir):
        for name in names:
            if name.endswith(".md"):
                src_uri = os.path.relpath(os.path.join(folder, name), docs_dir).replace(os.sep, "/")
                sources.append((src_uri, os.path.join(folder, name)))
    for site, repo in _state["source_of"].items():
        sources.append((site, os.path.join(_state["root"], repo)))
    for src_uri, path in sources:
        page_repo_dir = _page_repo_dir(src_uri)
        fenced = False
        with open(path, encoding="utf-8") as page:
            for line in page:
                if _FENCE.match(line):
                    fenced = not fenced
                if fenced:
                    continue
                for match in _MD_LINK.finditer(line):
                    target = match.group(3)
                    if re.match(r'^[a-z][a-z0-9+.-]*:', target) or target.startswith(("#", "/")):
                        continue
                    linked_path = target.partition("#")[0]
                    linked.add(posixpath.normpath(posixpath.join(page_repo_dir, linked_path)))
    return linked


def on_files(files, config):
    root = _state["root"]
    allowed = set()
    for pattern in config["extra"].get("mount", []):
        matches = glob.glob(os.path.join(root, pattern))
        if not matches:
            log.warning("extra.mount: %s matches nothing", pattern)
        allowed.update(os.path.relpath(path, root).replace(os.sep, "/") for path in matches)
    for site, repo in _state["source_of"].items():
        source = os.path.join(root, repo)
        if not os.path.exists(source):
            log.warning("extra.pages_from: %s does not exist", repo)
            continue
        files.append(File.generated(config, site, abs_src_path=source))
    linked = _linked(config)
    queue = sorted(linked)
    while queue:
        rel = queue.pop(0)
        if rel in _state["mounted"]:
            continue
        if rel not in allowed:
            continue  # not a mountable file: a page, a source file, or nothing (the strict build reports that)
        files.append(File(rel, root, config["site_dir"], config["use_directory_urls"]))
        _state["mounted"].add(rel)
        if rel.endswith(".html"):
            queue.extend(_explainer_links(rel, allowed))
    log.info("mounted %d linked file(s) from the repository", len(_state["mounted"]))
    return files


def _explainer_links(rel, allowed):
    """The repository files an explainer links that the site can serve; warns about every link it cannot."""
    found = []
    with open(os.path.join(_state["root"], rel), encoding="utf-8", errors="replace") as page:
        html = page.read()
    for target in sorted(set(_HTML_LINK.findall(html))):
        if "claude.ai/" in target and "/artifact" in target:
            log.warning("%s links a claude.ai artifact, which is private to its owner: %s", rel, target)
            continue
        if re.match(r'^[a-z][a-z0-9+.-]*:', target) or target.startswith(("#", "/", "data:")):
            continue
        path = posixpath.normpath(posixpath.join(posixpath.dirname(rel), target.partition("#")[0]))
        if path in allowed:
            found.append(path)
        else:
            log.warning("%s links %s, which the site does not serve", rel, path)
    return found


def _rewrite(target, page_repo_dir, page_site_dir):
    if re.match(r'^[a-z][a-z0-9+.-]*:', target) or target.startswith(("#", "/")):
        return target
    path, hash_, fragment = target.partition("#")
    repo_path = posixpath.normpath(posixpath.join(page_repo_dir, path))
    pages = _state["pages"] + "/"
    if repo_path in _state["site_for"]:
        site_path = _state["site_for"][repo_path]
    elif repo_path.startswith(pages):
        site_path = repo_path[len(pages):]
    elif repo_path in _state["mounted"]:
        site_path = repo_path
    elif os.path.exists(os.path.join(_state["root"], repo_path)):
        kind = "tree" if os.path.isdir(os.path.join(_state["root"], repo_path)) else "blob"
        return "%s/%s/%s/%s%s%s" % (_state["repo_url"], kind, _state["branch"], repo_path, hash_, fragment)
    else:
        return target  # the strict build reports it
    return posixpath.relpath(site_path, page_site_dir or ".") + hash_ + fragment


def _section(repo_path, name):
    full = os.path.join(_state["root"], repo_path)
    if not os.path.exists(full):
        return None
    lines, inside = [], False
    with open(full, encoding="utf-8") as source:
        for line in source:
            marker = _SECTION_LINE.search(line)
            if marker and marker.group(2) == name:
                if marker.group(1) == "start":
                    inside = True
                    continue
                return textwrap.dedent("".join(lines)).rstrip("\n") if inside else None
            if inside:
                lines.append(line)
    return None


def _check_sources(markdown, page):
    for block in _SOURCE_BLOCK.finditer(markdown):
        indent, repo_path, name, body = block.group(1), block.group(2), block.group(3), block.group(5)
        expected = _section(repo_path, name)
        if expected is None:
            log.warning("%s: no section '%s' in %s (docs:start/docs:end)", page.file.src_uri, name, repo_path)
            continue
        shown = "\n".join(_ANNOTATION.sub("", line[len(indent):] if line.startswith(indent) else line)
                          for line in body.split("\n"))
        shown = textwrap.dedent(shown).rstrip("\n")
        _state["checked"] += 1
        if shown != expected:
            log.warning("%s: the code block from %s#%s no longer matches the source; copy it again",
                        page.file.src_uri, repo_path, name)


_CONTRIBUTORS_BOX = re.compile(r'^(!!!|\?\?\?\+?) contributors\b')
_CONTRIBUTOR_ONLY = re.compile(r'^docs/(design|adr)/(?!rendered/)')


def _check_contributor_links(markdown, page):
    """On a page written for the site, a design note or ADR may be linked only inside a contributors box."""
    if page.file.src_uri in _state["source_of"]:
        return  # a served document is the repository's own text
    page_repo_dir = _page_repo_dir(page.file.src_uri)
    boxed = fenced = False
    for line in markdown.split("\n"):
        if _FENCE.match(line):
            fenced = not fenced
        if fenced:
            continue
        if _CONTRIBUTORS_BOX.match(line):
            boxed = True
            continue
        if boxed and line.strip() and not line.startswith("    "):
            boxed = False
        for match in _MD_LINK.finditer(line):
            target = match.group(3)
            if re.match(r'^[a-z][a-z0-9+.-]*:', target) or target.startswith(("#", "/")):
                continue
            repo_path = posixpath.normpath(posixpath.join(page_repo_dir, target.partition("#")[0]))
            if _CONTRIBUTOR_ONLY.match(repo_path) and not boxed:
                log.warning("%s links %s outside a contributors box (!!! contributors): a design note or ADR is "
                            "for people building Vellum, so a page for its users offers it only there",
                            page.file.src_uri, repo_path)


def _check_drawn_from(page):
    """A page written from design notes is held to the versions of them it was checked against."""
    for repo_path, recorded in (page.meta.get("drawn_from") or {}).items():
        full = os.path.join(_state["root"], repo_path)
        if not os.path.exists(full):
            log.warning("%s is drawn from %s, which does not exist", page.file.src_uri, repo_path)
            continue
        with open(full, "rb") as note:
            now = hashlib.sha256(note.read()).hexdigest()[:16]
        _state["locked"] = _state.get("locked", 0) + 1
        if str(recorded) != now:
            log.warning("%s is drawn from %s, which has changed since the page was checked against it: read the "
                        "page against the note, correct it if needed, then set its drawn_from hash to %s",
                        page.file.src_uri, repo_path, now)


def on_page_markdown(markdown, page, config, files):
    _check_sources(markdown, page)
    _check_drawn_from(page)
    _check_contributor_links(markdown, page)
    page_repo_dir = _page_repo_dir(page.file.src_uri)
    page_site_dir = posixpath.dirname(page.file.src_uri)
    out, fenced = [], False
    for line in markdown.split("\n"):
        if _FENCE.match(line):
            fenced = not fenced
        if not fenced:
            line = _MD_LINK.sub(
                lambda m: m.group(1) + m.group(2) + _rewrite(m.group(3), page_repo_dir, page_site_dir)
                + m.group(4) + m.group(5), line)
        out.append(line)
    return "\n".join(out)


_REPO_TITLE = "Opens the source repository on GitHub, which needs access"


_EXPLAINER_TITLE = "A standalone explainer page; use the browser's back button to return"


def on_page_content(html, page, config, files):
    """Marks each link into the repository, and each link to a standalone explainer, so neither reads as a page."""
    prefix = re.escape(_state["repo_url"] + "/")
    html = re.sub(r'<a href="(%s(?:blob|tree)/[^"]*)"' % prefix,
                  lambda m: '<a class="vl-repo" title="%s" href="%s"' % (_REPO_TITLE, m.group(1)), html)
    return re.sub(r'<a href="([^"]*docs/(?:design/rendered|published)/[^"]*\.html)"',
                  lambda m: '<a class="vl-explainer" title="%s" href="%s"' % (_EXPLAINER_TITLE, m.group(1)), html)


def on_post_build(config):
    # build.py holds this to a floor: a marker pattern that stops matching checks nothing and passes.
    log.info("checked %d code block(s) against their sources", _state["checked"])
    log.info("checked %d drawn-from note(s) against their recorded hashes", _state.get("locked", 0))
