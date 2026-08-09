package com.humanfactor.emf.repository.config;

import java.util.List;

/**
 * The set of declared {@link ConfigKey}s a component expects (production-readiness PROD-06). Passed to
 * {@link Config#validate(ConfigSchema)} for fail-fast boot validation, and rendered by {@link #toMarkdown()}
 * as the documented config reference so the docs cannot drift from the code.
 */
public final class ConfigSchema {

    private final List<ConfigKey> keys;

    public ConfigSchema(List<ConfigKey> keys) {
        this.keys = List.copyOf(keys);
    }

    public List<ConfigKey> keys() {
        return keys;
    }

    /** Renders the schema as a Markdown table — the single source for the config reference. */
    public String toMarkdown() {
        StringBuilder sb = new StringBuilder("| Key | Required | Default | Secret | Mutable | Description |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (ConfigKey k : keys) {
            sb.append("| `").append(k.key()).append("` | ")
                    .append(k.required() ? "yes" : "no").append(" | ")
                    .append(k.secret() ? "—" : (k.defaultValue() == null ? "—" : "`" + k.defaultValue() + "`"))
                    .append(" | ").append(k.secret() ? "yes" : "no")
                    .append(" | ").append(k.mutable() ? "yes" : "no")
                    .append(" | ").append(k.description()).append(" |\n");
        }
        return sb.toString();
    }
}
