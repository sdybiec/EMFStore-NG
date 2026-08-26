import type { SettingsStore } from "./settings.js";

/**
 * The web client kit's persisted **conflict-policy** registry (ADR 0016 phase 3) — the browser counterpart to the Java
 * `ConflictPolicyStore`/`ConflictPolicyManager`. Each project may override a workspace **default** merge policy; a
 * project with no override inherits it. Unlike the raw `WorkspaceFacade.update(policy)` call — where the policy is a
 * per-call string with nothing remembered — this store persists the choice (through the {@link SettingsStore}, so it
 * survives reloads) and lets an app resolve {@link policyFor} once and pass it in, or drive a per-project policy UI.
 *
 * <p>Policies are plain strings (`"PreferLocal"`, `"PreferIncoming"`, `"AbortOnHardConflict"`, or any custom name the
 * engine understands — see {@link MERGE_POLICIES}). The config is one JSON record in the settings blob; the store
 * lazily loads it once and caches it, writing through on every change. Listeners fire on an **effective**-policy change
 * (a project's resolved policy actually moved), matching the Java store — so a badge or properties dialog updates
 * immediately.
 */

/** The merge policies the transpiled engine ships with; the store accepts any string, so custom policies are allowed. */
export const MERGE_POLICIES = ["PreferLocal", "PreferIncoming", "AbortOnHardConflict"] as const;

/** A merge-policy name — one of {@link MERGE_POLICIES} or a custom engine policy. */
export type MergePolicy = (typeof MERGE_POLICIES)[number] | (string & {});

/** The default workspace policy when none has been set — matches the `WorkspaceFacade` verb defaults. */
export const DEFAULT_MERGE_POLICY: MergePolicy = "PreferLocal";

/** A change to the effective policy: `projectId` is the project whose resolved policy moved, or null when the default moved. */
export type PolicyListener = (projectId: string | null, policy: MergePolicy) => void;

/** The settings key the whole conflict-policy config is persisted under (one JSON record). */
const POLICY_KEY = "vellum.conflictPolicy";

interface PolicyConfig {
  default?: MergePolicy;
  overrides: Record<string, MergePolicy>;
}

export class ConflictPolicyStore {
  private cache: PolicyConfig | null = null;
  private loading: Promise<PolicyConfig> | null = null;
  private readonly listeners = new Set<PolicyListener>();

  /**
   * @param settings the persistence seam (a {@link SettingsStore} over the workspace store).
   * @param fallbackDefault the workspace default used until one is explicitly set; defaults to {@link DEFAULT_MERGE_POLICY}.
   */
  constructor(
    private readonly settings: SettingsStore,
    private readonly fallbackDefault: MergePolicy = DEFAULT_MERGE_POLICY,
  ) {}

  /** The effective policy for a project: its override if set, otherwise the workspace default. */
  async policyFor(projectId: string): Promise<MergePolicy> {
    const config = await this.config();
    return config.overrides[projectId] ?? config.default ?? this.fallbackDefault;
  }

  /** Whether the project carries an explicit override (vs. inheriting the default). */
  async hasOverride(projectId: string): Promise<boolean> {
    return Object.prototype.hasOwnProperty.call((await this.config()).overrides, projectId);
  }

  /** Sets a project's override, persisting it and firing listeners if its effective policy changed. */
  async setPolicy(projectId: string, policy: MergePolicy): Promise<void> {
    const before = await this.policyFor(projectId);
    const config = await this.config();
    config.overrides[projectId] = policy;
    await this.persist(config);
    if (before !== policy) {
      this.fire(projectId, policy);
    }
  }

  /** Removes a project's override so it inherits the default again, firing listeners if that changes its effective policy. */
  async clearOverride(projectId: string): Promise<void> {
    const config = await this.config();
    if (!Object.prototype.hasOwnProperty.call(config.overrides, projectId)) {
      return;
    }
    const before = config.overrides[projectId];
    delete config.overrides[projectId];
    await this.persist(config);
    const after = config.default ?? this.fallbackDefault;
    if (before !== after) {
      this.fire(projectId, after);
    }
  }

  /** The workspace default policy (the {@link fallbackDefault} until one is explicitly set). */
  async defaultPolicy(): Promise<MergePolicy> {
    const config = await this.config();
    return config.default ?? this.fallbackDefault;
  }

  /**
   * Changes the workspace default, persisting it. Fires a listener with a null projectId — "the default moved" — so a
   * listener can refresh every project that inherits it. A no-op (no fire) if the default is unchanged.
   */
  async setDefaultPolicy(policy: MergePolicy): Promise<void> {
    const config = await this.config();
    if ((config.default ?? this.fallbackDefault) === policy) {
      return;
    }
    config.default = policy;
    await this.persist(config);
    this.fire(null, policy);
  }

  /** A snapshot of the explicit overrides (project → policy); the default is not included. */
  async overrides(): Promise<Record<string, MergePolicy>> {
    return { ...(await this.config()).overrides };
  }

  /**
   * Subscribes to effective-policy changes. The callback receives the projectId and its new effective policy, or a null
   * projectId when the workspace default moved. Returns an unsubscribe function.
   */
  subscribe(listener: PolicyListener): () => void {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  }

  private async config(): Promise<PolicyConfig> {
    if (this.cache) return this.cache;
    if (!this.loading) {
      this.loading = this.load();
    }
    this.cache = await this.loading;
    return this.cache;
  }

  private async load(): Promise<PolicyConfig> {
    const raw = await this.settings.get(POLICY_KEY);
    if (!raw) return { overrides: {} };
    try {
      const parsed = JSON.parse(raw) as Partial<PolicyConfig>;
      return {
        ...(typeof parsed.default === "string" ? { default: parsed.default } : {}),
        overrides: parsed.overrides && typeof parsed.overrides === "object" ? { ...parsed.overrides } : {},
      };
    } catch {
      return { overrides: {} }; // a corrupt config reads as empty rather than throwing
    }
  }

  private async persist(config: PolicyConfig): Promise<void> {
    this.cache = config;
    await this.settings.set(POLICY_KEY, JSON.stringify(config));
  }

  private fire(projectId: string | null, policy: MergePolicy): void {
    for (const listener of this.listeners) {
      listener(projectId, policy);
    }
  }
}
