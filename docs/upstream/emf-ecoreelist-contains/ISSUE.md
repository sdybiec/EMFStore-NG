# EcoreEList.contains throws ClassCastException for a non-EObject on a dynamic list of five or more

*Ready to file at https://github.com/eclipse-emf/org.eclipse.emf/issues (or as a Discussion, which EMF's
CONTRIBUTING.md names as its preferred channel). Everything from the rule below down is the issue body; paste it as
is. The patch and the test it names are the two other files in this directory.*

---

## Summary

On a list of a **dynamic** class, `EcoreEList.contains(Object)` throws `ClassCastException` when it is asked about an
object that is not an `EObject`, but only once the list holds **five or more** elements. With four or fewer it answers
`false`, as it does for a generated class's list of any size. The same question gets two different answers depending
only on the list's size.

EMF.Edit runs into it in ordinary use. `ItemProviderAdapter.factorRemoveCommand` asks every child list whether it
contains each selected object, and a feature map row is selected as its `FeatureMap.Entry`. So in a reflective editor
on a dynamic model, selecting a feature map row throws, from the Delete action's enablement check, as soon as the
owner has a containment list of five or more elements.

## Versions

- Reproduced with `org.eclipse.emf.ecore` 2.40.0.v20250803-1633 and `org.eclipse.emf.edit` 2.23.0.v20250330-0741
  (the 2025-09 release).
- `contains` on master is unchanged. The patch below was made against
  `plugins/org.eclipse.emf.ecore/src/org/eclipse/emf/ecore/util/EcoreEList.java` as fetched on 2026-11-20 (git blob
  `6655d9b282add7466785ef694e8d84baefba4e43`).

## Reproduce

No files and no EMF.Edit are needed:

```java
EPackage p = EcoreFactory.eINSTANCE.createEPackage();
p.setName("p"); p.setNsPrefix("p"); p.setNsURI("urn:p");
EClass node = EcoreFactory.eINSTANCE.createEClass();
node.setName("Node");
p.getEClassifiers().add(node);
EReference children = EcoreFactory.eINSTANCE.createEReference();
children.setName("children"); children.setEType(node);
children.setContainment(true); children.setUpperBound(-1);
node.getEStructuralFeatures().add(children);

@SuppressWarnings("unchecked")
EList<EObject> list = (EList<EObject>) EcoreUtil.create(node).eGet(children);
for (int i = 1; i <= 5; i++) {
  list.add(EcoreUtil.create(node));
  System.out.println("size " + i + ": " + list.contains("not an EObject"));
}
```

This prints `false` four times, then throws:

```
java.lang.ClassCastException: class java.lang.String cannot be cast to class org.eclipse.emf.ecore.InternalEObject
	at org.eclipse.emf.ecore.util.EcoreEList.contains(EcoreEList.java:345)
```

Measured across the list kinds, at sizes 1 to 6:

| Many-valued reference of a dynamic class | sizes 1 to 4 | sizes 5 and 6 |
|---|---|---|
| containment | `false` | `ClassCastException` (cast to `InternalEObject`) |
| containment, `resolveProxies=false` | `false` | `ClassCastException` (cast to `InternalEObject`) |
| non-containment, no opposite | `false` | `false` |
| non-containment, single-valued opposite | `false` | `ClassCastException` (cast to `EObject`) |

`indexOf`, `lastIndexOf` and `remove(Object)` all answer correctly on the same lists (`-1`, `-1`, `false`). Only
`contains` casts its argument.

### Through EMF.Edit

The same defect surfaces in a reflective editor on a dynamic model, using only EMF's own `ResourceItemProviderAdapterFactory`
and `ReflectiveItemProviderAdapterFactory`. The model here is a library whose `writers` containment comes before a
`books` feature map grouping two derived containments. The tree's row for a book is a
`FeatureMapEntryWrapperItemProvider`, and `DeleteCommand.create(domain, row).canExecute()` throws (frames abridged; the
trace is from an editor's selection change):

```
java.lang.ClassCastException: class org.eclipse.emf.ecore.impl.EStructuralFeatureImpl$ContainmentUpdatingFeatureMapEntry
    cannot be cast to class org.eclipse.emf.ecore.InternalEObject
	at org.eclipse.emf.ecore.util.EcoreEList.contains(EcoreEList.java:345)
	at org.eclipse.emf.edit.provider.ItemProviderAdapter.factorRemoveCommand(ItemProviderAdapter.java:1349)
	at org.eclipse.emf.edit.provider.ItemProviderAdapter.createCommand(ItemProviderAdapter.java:1015)
	at org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain.createCommand(AdapterFactoryEditingDomain.java:461)
	at org.eclipse.emf.edit.command.RemoveCommand.create(RemoveCommand.java:111)
	at org.eclipse.emf.edit.command.DeleteCommand.prepareCommand(DeleteCommand.java:104)
	at org.eclipse.emf.common.command.AbstractCommand.canExecute(AbstractCommand.java:107)
	at org.eclipse.emf.edit.ui.action.CommandActionHandler.updateSelection(CommandActionHandler.java:99)
```

In an editor this fires on every selection of such a row. With a generated model, `writers.contains(entry)` answers
`false`, the loop reaches the feature map, and the delete works.

## Cause

In `contains`, the branch for lists of more than four elements guards its casts with `isInstance(object)`:

```java
if (size > 4)
{
  if (!isInstance(object))
  {
    return false;
  }
  else if (isContainment())
  {
    InternalEObject eObject = (InternalEObject)object;
```

and the single-valued-opposite branch below it casts with `((EObject)object).eGet(getInverseEReference())`. For a
dynamic class, `EcoreEList.Dynamic` passes `wrapperClassFor(eStructuralFeature.getEType().getInstanceClass())` as the
data class, and `wrapperClassFor` maps a null instance class to `Object.class`. So `isInstance` is true for every object,
and neither cast is guarded. (`Generic.isInstance` would consult the feature's type when the data class is null, but a
dynamic list never has a null data class.)

## Proposed fix

One guard, in `contains` only. An object that is not an `EObject` cannot be an element of a list for which `isEObject()`
holds, so answering `false` is exact:

```diff
       if (size > 4)
       {
-        if (!isInstance(object))
+        // An object that is not an EObject cannot be an element, and both branches below cast it. A dynamic
+        // class's list has Object as its data class, so isInstance alone does not exclude it.
+        //
+        if (!(object instanceof EObject) || !isInstance(object))
         {
           return false;
         }
```

This is deliberately narrower than changing `isInstance` for dynamic lists. `isInstance` also guards what an add
accepts, and tightening it would start rejecting adds that are accepted today.

Verified by running the reproductions above with the patched `EcoreEList` ahead of the 2.40.0 jar:

- Every row of the table answers `false` at every size.
- In the EMF.Edit reproduction, the row's delete is enabled. Executing it removes exactly that book (22,565 → 22,564
  feature map entries) and undo restores it. That is with EMF.Edit unchanged.

## Test

`EcoreEListContainsTest` (attached; JUnit 4, EMF's formatting) builds the three list kinds that throw. For each size from
1 to 6 it asserts that `contains` is `false` for a non-EObject and `true` for an element. Against 2.40.0 all three tests
fail, two with the cast to `InternalEObject` and one with the cast to `EObject`; with the patch all three pass. It
belongs in `tests/org.eclipse.emf.test.core`; the package is the maintainers' choice.

## Note on the `List` contract

`java.util.List.contains` lets an implementation throw `ClassCastException` for an incompatible type (an optional
exception). That does not cover this: the same list answers `false` for the same argument at four elements and throws at
five, and a generated class's list answers `false` at any size. EMF.Edit's own `factorRemoveCommand` relies on the
`false`.
