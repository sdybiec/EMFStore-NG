#!/usr/bin/env sh
# Mirror the two p2-only EMF UI bundles the `swt` profile needs into the local Maven
# repository, version-matched to the reactor's emf.edit 2.16.0 (EMF 2.20 release, 2019):
#
#   org.eclipse.emf:org.eclipse.emf.common.ui:2.18.0
#   org.eclipse.emf:org.eclipse.emf.edit.ui:2.17.0
#
# This is exactly what the emf-p2-mirror tooling (EMF-Model-Evolution) does — download
# each plugins/<id>_<osgiVersion>.jar from the Eclipse p2 site and install it with a
# curated POM — reduced to the two artifacts this module needs, since that mirror is
# pinned to a newer EMF (2.46) whose edit.ui would not match emf.edit 2.16.0. Run once,
# then `mvn -Pswt compile` (JFace, the SWT fragment, and the Platform UI bundles the
# curated POMs reference all resolve from Maven Central). Honours HTTPS_PROXY.
set -eu
DIR="$(cd "$(dirname "$0")" && pwd)"
SITE="https://download.eclipse.org/modeling/emf/emf/builds/release/2.20/plugins"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT

fetch_install() {
  id="$1"; osgi="$2"; ver="$3"; pom="$4"
  echo ">> $id $ver"
  curl -fsSL --max-time 180 -o "$TMP/$id.jar" "$SITE/${id}_${osgi}.jar"
  mvn -q install:install-file -Dfile="$TMP/$id.jar" -DpomFile="$DIR/$pom"
}

fetch_install org.eclipse.emf.common.ui 2.18.0.v20190507-0402 2.18.0 org.eclipse.emf.common.ui-2.18.0.pom
fetch_install org.eclipse.emf.edit.ui    2.17.0.v20190920-0412 2.17.0 org.eclipse.emf.edit.ui-2.17.0.pom
echo ">> done — now: mvn -Pswt compile"
