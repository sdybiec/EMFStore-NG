import {
  EAttribute,
  EContentAdapter,
  EReference,
  EventType,
  Resource,
  eventTypeName,
  isFeatureMapEntry,
  type EObject,
  type FeatureMapEntry,
  type Notification,
} from "@sapwood/core";
import { idOf, stored, subtreeOf, wireEntry, wireValue } from "./model.js";

/**
 * Records a Sapwood model's notifications as Vellum operations: the spike's counterpart of the desktop's
 * `NotificationTranslator`, kept to the shapes ADR 0022's phase-1 gate needs.
 *
 * Every rule below is one the desktop translator states, except the first. On the desktop a derived, transient
 * feature has no storage in generated code and so sends nothing; in Sapwood a derived feature the class does not
 * compute is stored in its slot and notifies like any other (Sapwood specification, *EObject contract*). So this
 * recorder does what the desktop never had to: it drops a notification on a feature Vellum does not store.
 *
 * What it does not handle it does not guess at: the notification is kept in {@link unhandled}, and a test asserts
 * that list is empty.
 */
export class VellumRecorder extends EContentAdapter {
  /** Operations recorded since the last {@link take}, in Vellum's wire form. */
  private pending: unknown[] = [];
  /** Notifications dropped because Vellum does not store their feature, for a test to look at. */
  readonly skipped: string[] = [];
  /** Notifications this recorder has no rule for. */
  readonly unhandled: string[] = [];
  /** Children a containment REMOVE has recorded as a reparent, so the ADD that is its second half is not recorded. */
  private readonly reparented = new Map<string, string>();
  /**
   * A containment REMOVE whose object had not yet left its container when it was reported, held until the next
   * notification says whether it was a move (an ADD of the same object to another containment) or a delete.
   *
   * The desktop translator needs no such thing: on Java EMF, by the time the old container's REMOVE is delivered the
   * object already has its new container, so the REMOVE alone says which it was. On Sapwood the REMOVE arrives with
   * the object still in its old container (observed in this spike, 2026-12-13). The delete's operations are built
   * when the REMOVE arrives, because once the object has left the resource the resource no longer knows its ID.
   */
  private heldRemove: { child: string; owner: string; feature: string; index: number; asDelete: unknown[] } | null = null;

  /** Watches `resource` and everything it contains. */
  static on(resource: Resource): VellumRecorder {
    const recorder = new VellumRecorder();
    resource.eAdapters().add(recorder);
    return recorder;
  }

  /** The operations recorded since the last call, and forgets them. */
  take(): unknown[] {
    this.settleHeldRemove(null);
    const out = this.pending;
    this.pending = [];
    return out;
  }

  override notifyChanged(n: Notification): void {
    super.notifyChanged(n); // follow containment, so new children are watched too
    if (n.isTouch || n.eventType === EventType.REMOVING_ADAPTER || n.eventType === EventType.RESOLVE) return;
    const { notifier, feature } = n;
    if (notifier instanceof Resource || feature === null) {
      this.unhandled.push(`${eventTypeName(n.eventType)} on a resource`);
      return;
    }
    const owner = notifier as EObject;
    this.settleHeldRemove(n);
    if (!stored(owner, feature)) {
      // A member viewed through a feature map is recorded from the map's own notification, which follows it; any
      // other transient feature is not stored by Vellum, so a write to it changes nothing Vellum holds.
      if (owner.eClass().eGroupOf(feature) === null) this.skipped.push(`${owner.eClass().name}.${feature.name}`);
      return;
    }
    if (this.reparented.size > 0 && !(feature instanceof EReference && feature.containment && n.eventType === EventType.ADD)) {
      this.reparented.clear();
    }
    if (feature.isFeatureMap) this.featureMap(owner, n);
    else if (feature instanceof EReference) this.reference(owner, feature, n);
    else if (feature instanceof EAttribute && !feature.many && n.eventType === EventType.SET) {
      this.emit({
        op: "attribute",
        element: idOf(owner),
        feature: feature.name,
        oldValue: wireValue(feature, n.oldValue),
        newValue: wireValue(feature, n.newValue),
      });
    } else this.unhandled.push(`${eventTypeName(n.eventType)} on ${owner.eClass().name}.${feature.name}`);
  }

  private featureMap(owner: EObject, n: Notification): void {
    const entries = (values: unknown): FeatureMapEntry[] =>
      (Array.isArray(values) ? values : [values]).filter(isFeatureMapEntry) as FeatureMapEntry[];
    const entryOp = (entry: FeatureMapEntry, isAdd: boolean, index: number) => {
      const { feature, value } = wireEntry(entry);
      const op: Record<string, unknown> = {
        op: "featureMap", element: idOf(owner), feature: n.feature!.name, isAdd, index, entryFeature: feature, entryValue: value,
      };
      // The mark the merge reads to treat two users' same add as one. An app writing operations by hand must
      // remember it; here it is read from the member's declaration.
      if (entry.eStructuralFeature.unique) op.unique = true;
      this.emit(op);
    };
    switch (n.eventType) {
      case EventType.ADD:
      case EventType.ADD_MANY:
        entries(n.newValue).forEach((entry, i) => entryOp(entry, true, Math.max(n.position, 0) + i));
        return;
      case EventType.REMOVE:
      case EventType.REMOVE_MANY:
        for (const entry of entries(n.oldValue)) entryOp(entry, false, Math.max(n.position, 0));
        return;
      default:
        this.unhandled.push(`${eventTypeName(n.eventType)} on the feature map ${owner.eClass().name}.${n.feature!.name}`);
    }
  }

  private reference(owner: EObject, reference: EReference, n: Notification): void {
    const element = idOf(owner);
    const feature = reference.name as string;
    const opposite = reference.eOpposite?.name ?? null;
    const position = Math.max(n.position, 0);
    switch (n.eventType) {
      case EventType.SET:
      case EventType.UNSET: {
        if (reference.containment) {
          this.unhandled.push(`a single-valued containment ${feature}: not in the spike's metamodel`);
          return;
        }
        const id = (v: unknown) => (v ? idOf(v as EObject) : null);
        this.emit({ op: "singleRef", element, feature, bidirectional: opposite !== null, opposite, oldValue: id(n.oldValue), newValue: id(n.newValue) });
        return;
      }
      case EventType.ADD: {
        const added = n.newValue as EObject;
        const addedId = idOf(added);
        if (reference.containment && this.heldRemove?.child === addedId) {
          // The second half of a move whose REMOVE was reported first: one reparent, not a delete and a create.
          const held = this.heldRemove;
          this.heldRemove = null;
          this.emit({
            op: "reparent", child: addedId, oldParent: held.owner, oldFeature: held.feature, oldIndex: held.index,
            newParent: element, newFeature: feature, newIndex: position,
          });
          return;
        }
        if (reference.containment && this.reparented.get(addedId) === `${element}.${feature}`) {
          this.reparented.delete(addedId); // the second half of a move the REMOVE already recorded
          return;
        }
        if (reference.containment) this.emit({ op: "createDelete", isDelete: false, elements: subtreeOf(added) });
        this.emit({
          op: "multiRef", element, feature, bidirectional: opposite !== null, opposite,
          isAdd: true, index: position, values: [addedId], unique: reference.unique,
        });
        return;
      }
      case EventType.REMOVE: {
        const removed = n.oldValue as EObject;
        const removedId = idOf(removed);
        if (reference.containment) {
          // By the time the remove is reported the object has its new container, if it has one: a move, not a delete.
          const parent = removed.eContainer();
          const via = removed.eContainmentFeature();
          if (parent && via && !(parent === owner && via === reference)) {
            const there = parent.eGet(via);
            const newIndex = via.many ? Math.max([...(there as Iterable<EObject>)].indexOf(removed), 0) : 0;
            this.reparented.set(removedId, `${idOf(parent)}.${via.name}`);
            this.emit({
              op: "reparent", child: removedId, oldParent: element, oldFeature: feature, oldIndex: position,
              newParent: idOf(parent), newFeature: via.name, newIndex,
            });
            return;
          }
        }
        const unlink = {
          op: "multiRef", element, feature, bidirectional: opposite !== null, opposite,
          isAdd: false, index: position, values: [removedId], unique: reference.unique,
        };
        if (reference.containment) {
          // Not yet known to be a move or a delete: hold it, with the delete's operations built while the ID is known.
          this.heldRemove = {
            child: removedId, owner: element, feature, index: position,
            asDelete: [unlink, { op: "createDelete", isDelete: true, elements: subtreeOf(removed) }],
          };
          return;
        }
        this.emit(unlink);
        return;
      }
      default:
        this.unhandled.push(`${eventTypeName(n.eventType)} on ${owner.eClass().name}.${feature}`);
    }
  }

  /** Records a held REMOVE as the delete it was, unless `next` is the ADD that makes it a move. */
  private settleHeldRemove(next: Notification | null): void {
    if (!this.heldRemove) return;
    const completes =
      next !== null &&
      next.eventType === EventType.ADD &&
      next.feature instanceof EReference &&
      next.feature.containment &&
      next.newValue !== null &&
      (next.newValue as EObject).eResource()?.getID(next.newValue as EObject) === this.heldRemove.child;
    if (completes) return;
    const held = this.heldRemove;
    this.heldRemove = null;
    for (const op of held.asDelete) this.emit(op);
  }

  private emit(op: unknown): void {
    this.pending.push(op);
  }
}
