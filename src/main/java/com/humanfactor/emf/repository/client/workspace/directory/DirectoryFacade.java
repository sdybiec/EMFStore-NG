package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.List;

/**
 * Client-side surface over the reserved structure metamodel (spec §6):
 * browse / resolve / create / rename / move / delete / search. All edits are ordinary
 * versioned operations, so they are offline-recordable, diffable, and mergeable.
 */
public final class DirectoryFacade {

    private final ProjectSpace projectSpace;

    public DirectoryFacade(ProjectSpace projectSpace) { this.projectSpace = projectSpace; }

    public DirNode tree(String path) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.tree — spec §6.1");
    }
    public ModelElementId resolve(String path) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.resolve — spec §6.2");
    }
    public String pathOf(ModelElementId id) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.pathOf — spec §6.2");
    }
    public ModelElementId createFolder(String parentPath, String name) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.createFolder — spec §6.3");
    }
    public ModelElementId createModel(String folderPath, String name, ModelElementId domainRoot) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.createModel — spec §6.3");
    }
    public void rename(ModelElementId id, String newName, OnConflict onConflict) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.rename — spec §6.3");
    }
    public void move(ModelElementId id, String destFolderPath, OnConflict onConflict, DirectoryConflictResolver resolver) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.move — spec §6.3");
    }
    public void delete(ModelElementId id, FolderDeletePolicy policy) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.delete — spec §6.3");
    }
    public List<SearchResult> search(SearchQuery query) {
        throw new UnsupportedOperationException("stub: DirectoryFacade.search — spec §6.4");
    }
}
