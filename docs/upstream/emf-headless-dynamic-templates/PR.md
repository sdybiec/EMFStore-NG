# JETEmitter.generate: throw when there is no template class to run

Fixes #121.

Outside a running Eclipse, a genmodel with `dynamicTemplates` generates an empty string from every template, and the generator writes it:

1. `GenModelGeneratorAdapterFactory.initialize` copies the attribute into the generator's options.
2. `AbstractGeneratorAdapter.setStaticTemplateClass` then skips the precompiled class.
3. `JETEmitter.initialize` compiles only when `EMFPlugin.IS_ECLIPSE_RUNNING`.
4. `JETEmitter.generate` returns `""` when it has no method to invoke.

Into an empty directory that writes empty files. In place, JMerge merges the empty source in and removes every `@generated` member. Either way the diagnostic is OK. On the Extended Library example's editor plug-in, 8 of 10 files came out empty, and in place `EXTLibraryEditor.java` went from 61,475 bytes to 6,038, with all 78 `@generated` members gone.

**The change.** `generate` throws a `JETException` when, after `initialize`, there is still no method to run. The existing handling does the rest:
- `generateJava` rethrows, and the adapter reports an ERROR diagnostic.
- `generateText` and `generateProperties` log the exception and do not write the file.

With the change, the same runs report ERROR and write nothing, and the existing editor is unchanged. The reproduction attached to #121 shows both.

**Inside Eclipse.** A dynamic template whose Java does not compile also leaves the emitter without a method; its errors are shown only as progress subtasks. It used to generate `""`, and it now fails the same way, with a message saying the template did not compile. That is a deliberate behaviour change, and it comes from reading the source: it was not run in an IDE. A dynamic template that compiles behaves exactly as before.
