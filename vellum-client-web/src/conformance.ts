import type { VellumTransport } from "./transport.js";
import type { ConformanceViolation } from "./endpoint.js";

/**
 * A project's metamodel as **data**, exactly as the server's own validator holds it (§14.1, ADR 0019 slice 6).
 *
 * <p>Opaque here on purpose. The browser does not interpret this object — it hands it back to the transpiled
 * engine, which runs the *same* `SchemaModelValidator` the server runs over the *same* projection. Reading its
 * fields in TypeScript would be the beginning of a second implementation of the schema rules, and a client-side
 * validator that disagrees with the server is worse than none: it either blocks a legal write (the worse failure)
 * or passes one the server refuses.
 */
export type ConformanceSchema = unknown;

/** The engine surface a {@link ConformanceValidator} needs: the transpiled validator, by whatever route. */
export interface ConformanceEngine {
  /**
   * Validates a project in `WireCodec` JSON against a schema in the codec's JSON, returning
   * `{"violations":[…]}` as a JSON string. This is `MergeCoreBundle.validateJson`, reached either directly or
   * through the worker RPC.
   */
  validateJson(projectJson: string, schemaJson: string): Promise<string> | string;
}

/**
 * The schema surface for conformance: fetches the projection the server enforces.
 *
 * <p>Separate from `MetamodelGateway` — which serves the `.ecore` **bytes** — because the two answer different
 * questions and only one of them is usable here. The artifact has been fetchable since ADR 0008 and the browser
 * could never do anything with it: parsing Ecore means EMF, and EMF does not transpile. The projection moves that
 * one step to the side that has EMF.
 */
export class ConformanceGateway {
  constructor(private readonly transport: VellumTransport) {}

  /**
   * This project's metamodel as data, or `null` when the server cannot describe what it checks. Requires READ.
   *
   * <p>**`null` is not "unconstrained".** A project's validator may be a registry entry the server cannot project
   * — an arbitrary predicate has no data form — so `null` means "this server cannot tell you the rules", and the
   * only correct reading is to validate server-side with
   * {@link import("./endpoint.js").RepositoryEndpoint.validate}. Treating it as "nothing to check" is the one
   * misreading this method makes possible, which is why it is named here rather than left to the type.
   */
  async schemaOf(projectId: string): Promise<ConformanceSchema | null> {
    const reply = await this.transport.request<{ schema: ConformanceSchema | null }>(
      "GET", `/projects/${seg(projectId)}/conformanceSchema`,
    );
    return reply.schema ?? null;
  }
}

/**
 * **Metamodel conformance, locally** — the browser kit's validator (§14.1, ADR 0019 slice 6), and the close of the
 * one genuine gap ADR 0019 §5 named: the schema was fetchable and nothing validated against it.
 *
 * <h2>Why it is not a validator written in TypeScript</h2>
 *
 * <p>It is the *server's* validator. The rules live in one transpilable Java class, the EMF side projects an
 * `.ecore` into data, and both runtimes run that class over that data — so there is nothing for a client and a
 * server to disagree about. A hand-written TypeScript reimplementation would have had to rediscover the two
 * deliberate under-reports (a required feature whose type has a default; an unsettable feature) and would have
 * reported violations the server does not the first time it got one of them wrong.
 *
 * <h2>What it is for, and what it is not</h2>
 *
 * <p>**For**: answering at edit time, with no round trip — the check that makes `REJECT` liveable for a writer
 * that has been offline, because it finds the bad edit when the user makes it rather than when the session is
 * pushed an hour later.
 *
 * <p>**Not** for deciding whether a commit will be accepted. That depends on the project's posture and on which
 * validator the server actually runs, neither of which is in the schema — and on a head that may have moved.
 * {@link import("./endpoint.js").RepositoryEndpoint.validate} is that question; this one is "is what I am holding
 * conformant?".
 *
 * <p>It also reports only what the projection can express. Whole-state invariants (uniqueness, containment
 * acyclicity), `EValidator`s and OCL are not in it and are not checked here — the same limits
 * {@code EcoreModelValidator} states on the server, for the same reason.
 */
export class ConformanceValidator {
  constructor(
    private readonly engine: ConformanceEngine,
    private readonly schema: ConformanceSchema,
  ) {}

  /**
   * The violations in `projectJson` (a `WireCodec` project — what a workspace session's `project()` returns).
   *
   * <p>Empty means the schema found nothing wrong, which is a real statement here: unlike a server verdict, there
   * is no "nobody looked" case, because a validator cannot be constructed without a schema.
   */
  async validate(projectJson: string): Promise<ConformanceViolation[]> {
    const reply = await this.engine.validateJson(projectJson, JSON.stringify(this.schema));
    const parsed = JSON.parse(typeof reply === "string" ? reply : await reply) as {
      violations?: ConformanceViolation[];
    };
    return parsed.violations ?? [];
  }

  /** Whether the project is conformant — the one-line form, for an editor that only wants to enable a button. */
  async isConformant(projectJson: string): Promise<boolean> {
    return (await this.validate(projectJson)).length === 0;
  }

  /**
   * The violations grouped by element id, which is the shape an editor actually renders: a decoration per
   * element, and a message per feature under it.
   */
  async byElement(projectJson: string): Promise<Map<string, ConformanceViolation[]>> {
    const grouped = new Map<string, ConformanceViolation[]>();
    for (const violation of await this.validate(projectJson)) {
      const existing = grouped.get(violation.element);
      if (existing) {
        existing.push(violation);
      } else {
        grouped.set(violation.element, [violation]);
      }
    }
    return grouped;
  }
}

/**
 * Builds a validator for `projectId`, or `null` when the server cannot describe what it checks — in which case
 * there is nothing to validate against locally and the server-side pre-flight is the only honest answer.
 */
export async function conformanceValidatorFor(
  gateway: ConformanceGateway,
  engine: ConformanceEngine,
  projectId: string,
): Promise<ConformanceValidator | null> {
  const schema = await gateway.schemaOf(projectId);
  return schema === null ? null : new ConformanceValidator(engine, schema);
}

/** One path segment, encoded — a project id may contain a slash. */
const seg = (value: string) => encodeURIComponent(value);
