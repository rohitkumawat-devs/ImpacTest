package com.impactest.engine.git;

import com.impactest.engine.model.ChangedFile;
import com.impactest.engine.model.ChangedFile.ChangeType;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.RenameDetector;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.transport.RefSpec;
import org.eclipse.jgit.treewalk.CanonicalTreeParser;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public class GitChangeDetector {

    public List<ChangedFile> detectChangedFiles(
            String repoPath,
            String baseRef,
            String targetRef,
            boolean javaOnly
    ) throws IOException, GitAPIException {

        try (Repository repository = openRepository(repoPath);
             Git git = new Git(repository)) {

            CanonicalTreeParser baseTree = prepareTreeParser(repository, baseRef);
            CanonicalTreeParser targetTree = prepareTreeParser(repository, targetRef);

            List<DiffEntry> rawDiffs = git.diff()
                    .setOldTree(baseTree)
                    .setNewTree(targetTree)
                    .call();

            RenameDetector renameDetector = new RenameDetector(repository);
            renameDetector.addAll(rawDiffs);
            List<DiffEntry> diffs = renameDetector.compute();

            List<ChangedFile> changedFiles = new ArrayList<>();

            for (DiffEntry entry : diffs) {
                ChangeType changeType = mapChangeType(entry.getChangeType());
                String newPath = entry.getNewPath();
                String oldPath = entry.getOldPath();

                String filePath;
                String recordedOldPath = null;

                if (changeType == ChangeType.DELETED) {
                    filePath = oldPath;
                    recordedOldPath = null;
                } else if (changeType == ChangeType.RENAMED) {
                    filePath = newPath;
                    recordedOldPath = oldPath;
                } else {
                    filePath = newPath;
                }

                if (javaOnly) {
                    boolean newIsJava = filePath != null && filePath.endsWith(".java");
                    boolean oldIsJava = recordedOldPath != null && recordedOldPath.endsWith(".java");
                    if (!newIsJava && !oldIsJava) {
                        continue;
                    }
                }

                changedFiles.add(new ChangedFile(filePath, changeType, recordedOldPath));
            }

            return changedFiles;
        }
    }

    /**
     * Clones the repository into a fresh temporary directory and checks out the exact targetRef commit.
     * Supports local branches, remote-only tracking branches (e.g., origin/feature), full SHAs, and tags.
     * Leaves the original repository completely untouched and isolates concurrent runs.
     */
    public Path createIsolatedWorkspace(String repoPath, String targetRef) throws IOException, GitAPIException {
        ObjectId targetCommitId;
        try (Repository repository = openRepository(repoPath)) {
            ObjectId resolved = repository.resolve(targetRef);
            if (resolved == null) {
                throw new IllegalArgumentException("Git reference not found: " + targetRef);
            }
            try (RevWalk walk = new RevWalk(repository)) {
                targetCommitId = walk.parseCommit(resolved).getId();
            }
        }

        Path workspace = Files.createTempDirectory("impactest-workspace-");
        try (Git clonedGit = Git.cloneRepository()
                .setURI(Path.of(repoPath).toAbsolutePath().toUri().toString())
                .setDirectory(workspace.toFile())
                .setCloneAllBranches(true)
                .call()) {

            // If targetRef only exists on a remote-tracking branch or tag in the source repo,
            // fetch refs/remotes/* and refs/tags/* so the commit object is present in the temp clone.
            if (!clonedGit.getRepository().getObjectDatabase().has(targetCommitId)) {
                clonedGit.fetch()
                        .setRemote("origin")
                        .setRefSpecs(
                                new RefSpec("+refs/remotes/*:refs/remotes/source/*"),
                                new RefSpec("+refs/tags/*:refs/tags/*")
                        )
                        .call();
            }

            // Fallback for detached HEAD commits not reachable from any branch or remote ref
            if (!clonedGit.getRepository().getObjectDatabase().has(targetCommitId)) {
                clonedGit.fetch()
                        .setRemote("origin")
                        .setRefSpecs(new RefSpec("+HEAD:refs/remotes/source/HEAD"))
                        .call();
            }

            clonedGit.checkout().setName(targetCommitId.getName()).call();
            return workspace;
        } catch (Exception e) {
            cleanupWorkspace(workspace);
            throw e;
        }
    }

    /**
     * Deletes the temporary isolated workspace directory (handles read-only .git files on Windows).
     */
    public void cleanupWorkspace(Path workspace) {
        if (workspace == null || !Files.exists(workspace)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(workspace)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            path.toFile().setWritable(true);
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }

    private Repository openRepository(String repoPath) throws IOException {
        File repoDir = new File(repoPath);
        File gitDir = new File(repoDir, ".git");
        if (!repoDir.exists() || !gitDir.exists()) {
            throw new IllegalArgumentException("Not a valid Git repository: " + repoPath);
        }
        return new FileRepositoryBuilder()
                .setGitDir(gitDir)
                .readEnvironment()
                .findGitDir()
                .build();
    }

    private CanonicalTreeParser prepareTreeParser(Repository repository, String ref) throws IOException {
        ObjectId objectId = repository.resolve(ref);
        if (objectId == null) {
            throw new IllegalArgumentException("Git reference not found: " + ref);
        }

        try (RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(objectId);
            ObjectId treeId = commit.getTree().getId();

            try (ObjectReader reader = repository.newObjectReader()) {
                CanonicalTreeParser treeParser = new CanonicalTreeParser();
                treeParser.reset(reader, treeId);
                return treeParser;
            }
        }
    }

    private ChangeType mapChangeType(DiffEntry.ChangeType jgitType) {
        return switch (jgitType) {
            case ADD, COPY -> ChangeType.ADDED;
            case MODIFY -> ChangeType.MODIFIED;
            case DELETE -> ChangeType.DELETED;
            case RENAME -> ChangeType.RENAMED;
        };
    }
}
