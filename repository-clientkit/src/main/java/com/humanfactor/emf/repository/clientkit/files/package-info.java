/**
 * File / blob attachment view-model for the workbench (milestone M9, drill-down
 * {@code docs/design/vellum-rcp-file-attachments.md}). {@link com.humanfactor.emf.repository.clientkit.files.BlobService} attaches
 * arbitrary files to a project so they version with it: the bytes go to the content-addressed blob store and the
 * project keeps only a {@code blobHash} reference on a {@code File} node
 * ({@link com.humanfactor.emf.repository.clientkit.files.Attachment}), so every existing mechanism — commit, update, history,
 * checkout, and choose-side merge — works unchanged. Attach hashes and caches bytes client-side for immediate,
 * offline-safe use ({@link com.humanfactor.emf.repository.clientkit.files.LocalBlobCache}); content uploads at commit time.
 *
 * <p>SWT-free and headless-testable over two seams — {@link com.humanfactor.emf.repository.clientkit.files.FileNodeStore} (the
 * versioned references) and {@link com.humanfactor.emf.repository.clientkit.files.BlobTransport} (the content bytes). Their
 * production bindings, {@link com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore} (over
 * {@code ProjectSpace}/{@code DirectoryFacade}) and {@link com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport} (over
 * {@code RepositoryHttpClient}), depend only on {@code repository-client} — never {@code repository-server}
 * (ADR 0001).
 */
package com.humanfactor.emf.repository.clientkit.files;
