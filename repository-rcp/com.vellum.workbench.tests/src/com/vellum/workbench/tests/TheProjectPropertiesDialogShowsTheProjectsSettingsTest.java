package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.settings.SettingsFacade;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.dialogs.ProjectPropertiesDialog;
import com.vellum.workbench.ui.services.ConflictPolicyService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swtbot.swt.finder.SWTBot;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.junit.SWTBotJunit4ClassRunner;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotButton;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * <b>The project properties dialog shows what the project itself sets, and offers an admin to share theirs</b>
 * (docs/design/reserved-settings-model.md, "As built"). Driven as a user would: the dialog is opened without blocking,
 * then its rows are read and its buttons pressed through SWTBot, the confirmation answered, and the working copy
 * inspected for what the press recorded.
 *
 * <p>The dialog is built directly rather than through the Model Repositories view, because what is under test is the
 * dialog's handling of a project's settings, a role and a working copy, and those are the three things its
 * constructor takes. {@code ProjectPropertiesHandler} adds only the lookup of an already-open working copy.
 */
@RunWith(SWTBotJunit4ClassRunner.class)
public class TheProjectPropertiesDialogShowsTheProjectsSettingsTest {

    private static final String SHARE = "Share my conflict settings with the project…";
    private static final String RECORDED = "Recorded — push to share it";

    private final SWTBot bot = new SWTBot();
    private final List<String> overridden = new ArrayList<>();

    @After
    public void closeLeftoversAndForgetOverrides() {
        for (SWTBotShell shell : bot.shells()) {
            if (shell.getText().startsWith("Project Properties") || shell.getText().equals("Share Conflict Settings")) {
                shell.close();
            }
        }
        overridden.forEach(ConflictPolicyService.get()::clearOverride);
    }

    @Test
    public void anAdminSharesTheirPolicyAndItIsRecordedAsOnePendingChange() {
        String project = "ppd-share";
        ProjectSpace space = space(project, false);
        override(project, ConflictPolicy.KEEP_THEIRS);

        SWTBotShell dialog = open(project, "alice", Role.ADMIN, space);
        assertTrue(texts(dialog).contains("Nothing — each user's own choice applies"));
        assertTrue("with nothing set by the project, the installation's own choice is editable",
                dialog.bot().comboBox().isEnabled());

        dialog.bot().button(SHARE).click();
        SWTBotShell confirm = bot.shell("Share Conflict Settings");
        assertTrue("the confirmation says what would be recorded: " + texts(confirm),
                texts(confirm).stream().anyMatch(t -> t.contains("Resolve conflicts: Keep theirs")));
        confirm.bot().button("OK").click();

        assertEquals("one change, so it is pushed or refused as one", 1, space.pendingOperations().size());
        assertTrue(Settings.touches(space.pendingOperations().get(0)));
        assertEquals(Optional.of("KEEP_THEIRS"),
                new SettingsFacade(space).current().flatMap(ProjectSettings::policy));
        SWTBotButton pressed = dialog.bot().button(RECORDED);
        assertFalse("the offer is not made twice", pressed.isEnabled());

        dialog.bot().button("Cancel").click();
        assertEquals("Cancel leaves the installation's own choice as it was",
                ConflictPolicy.KEEP_THEIRS, ConflictPolicyService.get().policyFor(project));
    }

    @Test
    public void cancellingTheConfirmationRecordsNothing() {
        String project = "ppd-cancel";
        ProjectSpace space = space(project, false);
        override(project, ConflictPolicy.KEEP_MINE);

        SWTBotShell dialog = open(project, "alice", Role.ADMIN, space);
        dialog.bot().button(SHARE).click();
        bot.shell("Share Conflict Settings").bot().button("Cancel").click();

        assertTrue("nothing is shared without the confirmation", space.pendingOperations().isEmpty());
        assertTrue("and the offer stands", dialog.bot().button(SHARE).isEnabled());
        dialog.bot().button("Cancel").click();
    }

    @Test
    public void aWriterSeesTheProjectsSettingsReadOnlyAndIsOfferedNothing() {
        String project = "ppd-writer";
        ProjectSpace space = space(project, true);

        SWTBotShell dialog = open(project, "bob", Role.WRITER, space);
        assertTrue("the project's policy and its rule count are shown: " + texts(dialog),
                texts(dialog).contains("Keep theirs; 1 feature rule"));
        assertFalse("the project names a policy, so the installation's own choice would apply to nothing",
                dialog.bot().comboBox().isEnabled());
        assertFalse("a writer's push of a settings change would be refused, so none is offered",
                buttonTexts(dialog).contains(SHARE));

        dialog.bot().button("OK").click();
        assertFalse("OK applied a choice the disabled combo could not have made",
                ConflictPolicyService.get().store().hasOverride(project));
        assertTrue("and the working copy is untouched", space.pendingOperations().isEmpty());
    }

    @Test
    public void withoutAnOpenWorkingCopyTheDialogSaysWhereTheSettingsAre() {
        String project = "ppd-closed";
        SWTBotShell dialog = open(project, "alice", Role.ADMIN, null);
        assertTrue(texts(dialog).contains("— (open the project to see the conflict settings it carries)"));
        assertTrue("with nothing known about the project, the installation's own choice is editable",
                dialog.bot().comboBox().isEnabled());
        assertFalse("and nothing can be shared without a working copy to record it in",
                buttonTexts(dialog).contains(SHARE));
        dialog.bot().button("Cancel").click();
    }

    // ---- fixture ---------------------------------------------------------------------------------------------------

    /** A working copy at v1 holding one book and, when asked, committed settings: KEEP_THEIRS and one key rule. */
    private static ProjectSpace space(String project, boolean withSettings) {
        InMemoryProject state = new InMemoryProject();
        state.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        if (withSettings) {
            SettingsEdits.setConflictPolicy(state, "KEEP_THEIRS").apply(state);
            SettingsEdits.addRule(state, "books", null, "isbn", null).apply(state);
        }
        return new ProjectSpace(project, state, VersionId.of("v1"));
    }

    private void override(String project, ConflictPolicy policy) {
        ConflictPolicyService.get().setPolicy(project, policy);
        overridden.add(project);
    }

    /** Opens the dialog without blocking, on the display thread, and returns its shell. */
    private SWTBotShell open(String project, String user, Role role, ProjectSpace space) {
        RemoteProjectDetails details = new RemoteProjectDetails(project, VersionId.of("v1"), user, "init",
                List.of("trunk"), Map.of(user, role));
        UIThreadRunnable.syncExec(() -> {
            ProjectPropertiesDialog dialog = new ProjectPropertiesDialog(
                    Display.getDefault().getActiveShell(), details, user, space);
            dialog.setBlockOnOpen(false);
            dialog.open();
        });
        SWTBotShell shell = bot.shell("Project Properties — " + project);
        shell.activate();
        return shell;
    }

    /** Every label's text in the shell, read on the display thread. */
    private static List<String> texts(SWTBotShell shell) {
        return UIThreadRunnable.syncExec(() -> {
            List<String> out = new ArrayList<>();
            collect(shell.widget, Label.class, out);
            return out;
        });
    }

    private static List<String> buttonTexts(SWTBotShell shell) {
        return UIThreadRunnable.syncExec(() -> {
            List<String> out = new ArrayList<>();
            collect(shell.widget, Button.class, out);
            return out;
        });
    }

    private static void collect(Control control, Class<?> type, List<String> out) {
        if (type.isInstance(control)) {
            out.add(control instanceof Label label ? label.getText() : ((Button) control).getText());
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                collect(child, type, out);
            }
        }
    }
}
