/**
 * File / blob attachment view-model for the workbench (milestone M9, drill-down
 * {@code docs/design/vellum-rcp-file-attachments.md}). {@link com.vellum.workbench.core.files.BlobService} attaches
 * arbitrary files to a project so they version with it: the bytes go to the content-addressed blob store and the
 * project keeps only a {@code blobHash} reference on a {@code File} node
 * ({@link com.vellum.workbench.core.files.Attachment}), so every existing mechanism — commit, update, history,
 * checkout, and choose-side merge — works unchanged. Attach hashes and caches bytes client-side for immediate,
 * offline-safe use ({@link com.vellum.workbench.core.files.LocalBlobCache}); content uploads at commit time.
 *
 * <p>SWT-free and headless-testable over two seams — {@link com.vellum.workbench.core.files.FileNodeStore} (the
 * versioned references) and {@link com.vellum.workbench.core.files.BlobTransport} (the content bytes). Their
 * production bindings, {@link com.vellum.workbench.core.files.ProjectSpaceFileNodeStore} (over
 * {@code ProjectSpace}/{@code DirectoryFacade}) and {@link com.vellum.workbench.core.files.HttpBlobTransport} (over
 * {@code RepositoryHttpClient}), depend only on {@code repository-client} — never {@code repository-server}
 * (ADR 0001).
 */
package com.vellum.workbench.core.files;
