# JETMark, JETProblemListener: read messages through CodeGenPlugin.INSTANCE

`JETMark.format` and `JETProblemListener.getMessage` read their strings through `CodeGenPlugin.getPlugin()`, which is null outside Eclipse, so reporting any template problem there throws a NullPointerException instead of the problem. `CodeGenPlugin.INSTANCE`, the `EMFPlugin` resource locator, serves the same strings inside Eclipse, where it delegates to the plug-in, and outside it, as `JMerger` and `ASTFacadeHelper` already use it.

Narrowed to these two lines after review; the standalone name validation is dropped.
