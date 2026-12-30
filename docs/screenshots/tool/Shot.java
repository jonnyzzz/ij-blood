import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.ide.DataManager;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationsManager;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.actionSystem.EditorActionManager;
import com.intellij.openapi.editor.impl.DocumentMarkupModel;
import com.intellij.openapi.editor.actionSystem.TypedAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.StartupActivity;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.wm.WindowManager;
import java.awt.Container;
import java.awt.Desktop;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import javax.swing.JFrame;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTable;
import javax.swing.JTree;
import javax.swing.text.JTextComponent;
import javax.swing.RootPaneContainer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** Does what the script says, one line after the other, and saves pictures of the IDE's window. See make.py. */
public class Shot implements StartupActivity.DumbAware {
    private static final int FRAME = 100;

    private final ExecutorService writer = Executors.newFixedThreadPool(3);
    private volatile String unwritten;
    private Project project;
    private JFrame frame;
    private Path out;
    private Timer recorder;
    private long start;
    private int width = 1280, height = 800, scale = 2;
    private final StringBuilder captions = new StringBuilder();

    @Override
    public void runActivity(Project project) {
        String script = System.getenv("SHOT_SCRIPT");
        if (script == null) return;
        this.project = project;
        out = Path.of(System.getenv("SHOT_OUT"));
        // Another project that the script opens
        if (System.setProperty("shot.started", "true") != null) return;
        Thread thread = new Thread(() -> {
            try {
                List<String> lines = Files.readAllLines(Path.of(script));
                DumbService.getInstance(project).waitForSmartMode();
                onScreen(this::prepare);
                for (String line : lines) {
                    if (line.isBlank() || line.startsWith("#")) continue;
                    String[] parts = line.split(" ", 2);
                    run(parts[0], parts.length > 1 ? parts[1] : "");
                }
                if (!captions.isEmpty()) Files.writeString(out.resolve("captions.txt"), captions);
                writer.shutdown();
                if (!writer.awaitTermination(2, TimeUnit.MINUTES)) throw new IllegalStateException("The pictures take too long");
                if (unwritten != null) throw new IllegalStateException(unwritten);
                if (!Files.exists(out.resolve("failed"))) Files.writeString(out.resolve("done"), "");
            } catch (Throwable problem) {
                try { Files.writeString(out.resolve("failed"), String.valueOf(problem)); } catch (Exception ignored) { }
                throw new RuntimeException(problem);
            }
        }, "shot");
        thread.setDaemon(true);
        thread.start();
    }

    private void onScreen(Runnable action) throws Exception {
        ApplicationManager.getApplication().invokeAndWait(action);
    }

    private void prepare() {
        frame = WindowManager.getInstance().getFrame(project);
        frame.setExtendedState(JFrame.NORMAL);
        // Colors and errors come sooner than after the usual 300 ms, since nobody waits for them here
        com.intellij.codeInsight.daemon.DaemonCodeAnalyzerSettings.getInstance().setAutoReparseDelay(50);
        frame.setSize(width, height);
        for (String id : ToolWindowManager.getInstance(project).getToolWindowIds()) ToolWindowManager.getInstance(project).getToolWindow(id).hide();
        for (var file : FileEditorManager.getInstance(project).getOpenFiles()) FileEditorManager.getInstance(project).closeFile(file);
    }

    /** What the IDE says about its license isn't about the plugin. */
    private static void hideLicense(Container parent) {
        for (var child : parent.getComponents()) {
            if (child.getClass().getName().contains("BalloonImpl") && find((Container) child, JComponent.class, x -> x.getClass().getName().contains("ParameterInfo")) == null || child.getAccessibleContext() != null && String.valueOf(child.getAccessibleContext().getAccessibleName()).endsWith("Trial")) child.setVisible(false);
            else if (child instanceof Container inside) hideLicense(inside);
        }
    }

    private Editor editor() {
        return FileEditorManager.getInstance(project).getSelectedTextEditor();
    }

    private void run(String command, String text) throws Exception {
        switch (command) {
            // The window's width and height, and how many pixels each of its points gets
            case "size" -> onScreen(() -> {
                String[] numbers = text.split(" ");
                width = Integer.parseInt(numbers[0]);
                height = Integer.parseInt(numbers[1]);
                scale = Integer.parseInt(numbers[2]);
                frame.setSize(width, height);
            });
            // The status bar without the file's path, which is a temporary one for the standard library
            case "nopath" -> onScreen(() -> {
                var settings = com.intellij.ide.ui.UISettings.getInstance();
                settings.setShowNavigationBar(false);
                settings.fireUISettingsChanged();
            });
            // What the video says below the window from here on
            case "caption" -> onScreen(() -> captions.append(milliseconds()).append('\t').append(text).append('\n'));
            case "wait" -> Thread.sleep(Long.parseLong(text));
            case "open" -> onScreen(() -> {
                var target = LocalFileSystem.getInstance().refreshAndFindFileByPath(project.getBasePath() + "/" + text);
                FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, target, 0, 0), true);
            });
            // Behind this text, whose first `|` is where the caret goes
            case "caret" -> onScreen(() -> {
                Editor editor = editor();
                int start = editor.getDocument().getText().indexOf(text.replaceFirst("\\|", ""));
                if (start < 0) throw new IllegalStateException("There is no " + text);
                editor.getCaretModel().moveToOffset(start + Math.max(0, text.indexOf('|')));
                editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
            });
            // The text between its two `|`
            case "select" -> onScreen(() -> {
                String code = text.replace("\\n", "\n");
                Editor editor = editor();
                int start = editor.getDocument().getText().indexOf(code.replace("|", ""));
                if (start < 0) throw new IllegalStateException("There is no " + text);
                editor.getSelectionModel().setSelection(start + code.indexOf('|'), start + code.lastIndexOf('|') - 1);
                editor.getCaretModel().moveToOffset(start + code.lastIndexOf('|') - 1);
                editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
            });
            case "delete" -> onScreen(() -> WriteCommandAction.runWriteCommandAction(project, () -> {
                var document = editor().getDocument();
                String unwanted = text.replace("\\n", "\n");
                int start = document.getText().indexOf(unwanted);
                if (start < 0) throw new IllegalStateException("There is no " + text);
                document.deleteString(start, start + unwanted.length());
            }));
            case "top" -> onScreen(() -> editor().getScrollingModel().scrollTo(new LogicalPosition(Integer.parseInt(text), 0), ScrollType.CENTER));
            case "type" -> {
                for (char c : text.replace("\\n", "\n").toCharArray()) {
                    onScreen(() -> {
                        Editor editor = editor();
                        var context = DataManager.getInstance().getDataContext(editor.getContentComponent());
                        if (c == '\n') CommandProcessor.getInstance().executeCommand(project, () -> EditorActionManager.getInstance().getActionHandler(IdeActions.ACTION_EDITOR_ENTER).execute(editor, null, context), "Enter", null);
                        else TypedAction.getInstance().actionPerformed(editor, c, context);
                    });
                    // A person stops between words, and the IDE uses that to look at the code
                    Thread.sleep(c == '\n' ? 450 : " ,:(".indexOf(c) >= 0 ? 170 : 75);
                }
            }
            case "action" -> onScreen(() -> {
                var action = ActionManager.getInstance().getAction(text);
                if (action == null) throw new IllegalStateException("There is no action " + text);
                Editor editor = editor();
                ActionManager.getInstance().tryToExecute(action, null, editor == null ? frame.getRootPane() : editor.getContentComponent(), "shot", true);
            });
            case "window" -> onScreen(() -> {
                var window = ToolWindowManager.getInstance(project).getToolWindow(text);
                if (window == null) throw new IllegalStateException("There is no tool window " + text);
                window.show();
            });
            case "hide" -> onScreen(() -> ToolWindowManager.getInstance(project).getToolWindow(text).hide());
            case "close" -> onScreen(() -> {
                for (var popup : JBPopupFactory.getInstance().getChildPopups(frame.getRootPane())) popup.cancel();
                for (var popup : JBPopupFactory.getInstance().getChildPopups(editor().getContentComponent())) popup.cancel();
            });
            case "complete" -> onScreen(() -> new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor()));
            // The IDE shows a list only at an editor with the focus
            case "focus" -> onScreen(() -> {
                Desktop.getDesktop().requestForeground(true);
                frame.toFront();
                IdeFocusManager.getInstance(project).requestFocus(editor().getContentComponent(), true);
            });
            // The IDE closes its hints and lists without it
            case "active" -> { for (int i = 0; !frame.isActive(); i++) { if (i > 100) throw new IllegalStateException("The window has no focus"); Thread.sleep(50); } }
            case "listed" -> onScreen(() -> {
                if (LookupManager.getActiveLookup(editor()) == null) throw new IllegalStateException("No completion is shown. Has the editor the focus? " + editor().getContentComponent().hasFocus() + ", " + frame.isActive());
            });
            // How long it takes until an error or a warning with this text shows, or with `gone ` before it, until it's gone
            case "until" -> {
                boolean isGone = text.startsWith("gone ");
                String wanted = isGone ? text.substring(5) : text;
                began = System.nanoTime();
                for (boolean[] has = {isGone}; has[0] == isGone; ) {
                    if (System.nanoTime() - began > 20_000_000_000L) { say("NOT after 20 s: " + text); break; }
                    onScreen(() -> { has[0] = false; for (var shown : DocumentMarkupModel.forDocument(editor().getDocument(), project, true).getAllHighlighters()) if (HighlightInfo.fromRangeHighlighter(shown) instanceof HighlightInfo info && info.getDescription() != null && info.getDescription().contains(wanted)) has[0] = true; });
                    if (has[0] != isGone) say(text + " after " + (System.nanoTime() - began) / 1_000_000 + " ms");
                    Thread.sleep(20);
                }
            }
            // All errors and warnings with their text in the code
            case "problems" -> onScreen(() -> { for (var shown : DocumentMarkupModel.forDocument(editor().getDocument(), project, true).getAllHighlighters()) if (HighlightInfo.fromRangeHighlighter(shown) instanceof HighlightInfo info && info.getDescription() != null) say("  " + info.getSeverity() + " `" + info.getText() + "`: " + info.getDescription()); });
            // `Light` or `Dark`, for the editor only
            case "scheme" -> onScreen(() -> {
                var manager = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance();
                String all = "";
                for (var scheme : manager.getAllSchemes()) { all += scheme.getName() + ", "; if (scheme.getName().replace("_@user_", "").equals(text)) { manager.setGlobalScheme(scheme); return; } }
                throw new IllegalStateException("No scheme " + text + " but " + all);
            });
            // What completion offers here, without a popup that needs the focus
            case "offers" -> { began = System.nanoTime(); onScreen(() -> new CodeCompletionHandlerBase(CompletionType.BASIC, false, false, true).invokeCompletion(project, editor())); Thread.sleep(1500); onScreen(() -> { var list = LookupManager.getActiveLookup(editor()); say(text + ": " + (list == null ? "no list" + (frame.isActive() ? "" : ", but the window has no focus") : list.getItems().size() + " " + list.getItems().stream().limit(12).map(x -> { var shown = new com.intellij.codeInsight.lookup.LookupElementPresentation(); x.renderElement(shown); return shown.getItemText(); }).toList())); }); }
            case "error" -> onScreen(() -> {
                for (var shown : DocumentMarkupModel.forDocument(editor().getDocument(), project, true).getAllHighlighters()) {
                    if (HighlightInfo.fromRangeHighlighter(shown) instanceof HighlightInfo info && info.getSeverity() == HighlightSeverity.ERROR && info.getDescription().contains(text)) return;
                }
                throw new IllegalStateException("There is no error " + text);
            });
            case "warning" -> onScreen(() -> {
                for (var shown : DocumentMarkupModel.forDocument(editor().getDocument(), project, true).getAllHighlighters()) {
                    if (HighlightInfo.fromRangeHighlighter(shown) instanceof HighlightInfo info && info.getDescription() != null && info.getDescription().contains(text)) { say("ok " + info.getSeverity() + " " + info.getText() + ": " + info.getDescription()); return; }
                }
                throw new IllegalStateException("There is no warning " + text);
            });
            case "smart" -> { began = System.nanoTime(); for (int calm = 0; calm < 30; calm++) { if (DumbService.isDumb(project)) { calm = 0; DumbService.getInstance(project).waitForSmartMode(); } Thread.sleep(100); } say("smart after " + (System.nanoTime() - began) / 1_000_000 + " ms"); }
            case "later" -> ApplicationManager.getApplication().invokeLater(() -> {
                began = System.nanoTime();
                ActionManager.getInstance().tryToExecute(ActionManager.getInstance().getAction(text), null, editor().getContentComponent(), "shot", true);
            });
            case "dialog" -> { // Waits for one with this title
                for (int i = 0; dialog(text) == null; i++) { if (i > 600) { String all = ""; for (Window w : Window.getWindows()) all += w.isShowing() + " " + w.getBounds() + w.getClass().getSimpleName() + ":" + (w instanceof JDialog d ? d.getTitle() : "") + "; "; throw new IllegalStateException("No dialog " + text + " but " + all); } Thread.sleep(50); }
                say("dialog " + text + " after " + (System.nanoTime() - began) / 1_000_000 + " ms");
                Thread.sleep(700);
            }
            case "fill" -> inDialog(d -> { var field = find(d, com.intellij.ui.EditorTextField.class, x -> true); field.setText(text); });
            // `0 1 text` for the second column of the first row
            case "cell" -> inDialog(d -> { String[] p = text.split(" ", 3); var table = find(d, JTable.class, x -> true); if (table.isEditing()) table.getCellEditor().stopCellEditing(); table.setValueAt(p[2], Integer.parseInt(p[0]), Integer.parseInt(p[1])); });
            // A line of a list, and `0 text` for the first text field
            case "pick" -> inDialog(d -> { boolean[] found = {false}; find(d, JList.class, x -> { for (int i = 0; i < x.getModel().getSize(); i++) if (line(x, i).contains(text)) { x.setSelectedIndex(i); found[0] = true; } return found[0]; }); if (!found[0]) throw new IllegalStateException("No list with " + text); });
            case "field" -> inDialog(d -> { String[] p = text.split(" ", 2); int[] at = {Integer.parseInt(p[0])}; find(d, JTextComponent.class, x -> x.isShowing() && x.isEditable() && at[0]-- == 0).setText(p[1]); });
            case "plus" -> inDialog(d -> find(d, com.intellij.openapi.actionSystem.impl.ActionButton.class, x -> true).click());
            case "press" -> { began = System.nanoTime(); var d = dialog(""); var button = find(d, JButton.class, x -> text.equals(x.getText()));
                if (button == null) throw new IllegalStateException("No button " + text);
                ApplicationManager.getApplication().invokeLater(button::doClick, com.intellij.openapi.application.ModalityState.stateForComponent(d)); }
            case "closed" -> { for (int i = 0; dialog("") != null; i++) { if (i > 1200) throw new IllegalStateException("Still open: " + dialog("").getTitle()); Thread.sleep(50); }
                onScreen(() -> say("closed after " + (System.nanoTime() - began) / 1_000_000 + " ms")); }
            case "texts" -> inDialog(d -> say("dialog says: " + texts(d)));
            case "shoot" -> inDialog(d -> { var image = new BufferedImage(d.getRootPane().getWidth() * 2, d.getRootPane().getHeight() * 2, BufferedImage.TYPE_INT_RGB); var g = image.createGraphics(); g.scale(2, 2); d.getRootPane().paint(g); write(image, out.resolve(text + ".png").toFile()); });
            case "has" -> onScreen(() -> { String[] p = text.split(" ", 2); boolean has; try { FileDocumentManager.getInstance().saveAllDocuments(); has = Files.readString(Path.of(project.getBasePath(), p[0])).contains(p[1]); } catch (java.io.IOException e) { throw new RuntimeException(e); }
                if (!has) throw new IllegalStateException("Not in the file: " + text); say("ok " + text); });
            // New | Blood File next to the first file, through the popup that asks for a name
            case "newfile" -> {
                String[] p = text.split(" ");
                onScreen(() -> { var target = LocalFileSystem.getInstance().refreshAndFindFileByPath(project.getBasePath() + "/" + p[0]);
                    var window = ToolWindowManager.getInstance(project).getToolWindow("Project"); window.activate(null, true);
                    com.intellij.ide.projectView.ProjectView.getInstance(project).select(null, target, true); });
                Thread.sleep(2500);
                ApplicationManager.getApplication().invokeLater(() -> { var tree = com.intellij.ide.projectView.ProjectView.getInstance(project).getCurrentProjectViewPane().getTree();
                    say("in New: " + java.util.Arrays.stream(((com.intellij.openapi.actionSystem.DefaultActionGroup) ActionManager.getInstance().getAction("NewGroup")).getChildActionsOrStubs()).map(a -> String.valueOf(ActionManager.getInstance().getId(a))).filter(i -> i.contains("blood") || i.equals("NewFile")).toList());
                    ActionManager.getInstance().tryToExecute(ActionManager.getInstance().getAction("com.jonnyzzz.blood.NewFile"), null, tree, "ProjectViewPopup", true); });
                javax.swing.JTextField[] found = {null};
                for (int i = 0; found[0] == null; i++) { if (i > 100) throw new IllegalStateException("No popup for the name"); Thread.sleep(100);
                    ApplicationManager.getApplication().invokeAndWait(() -> { for (Window w : Window.getWindows()) if (w.isShowing() && w != frame && w instanceof Container c && found[0] == null) found[0] = find(c, javax.swing.JTextField.class, x -> x.isShowing()); }, com.intellij.openapi.application.ModalityState.any()); }
                ApplicationManager.getApplication().invokeAndWait(() -> found[0].setText(p[1]), com.intellij.openapi.application.ModalityState.any());
                Thread.sleep(500);
                ApplicationManager.getApplication().invokeAndWait(() -> write(paint(), out.resolve("newfile.png").toFile()), com.intellij.openapi.application.ModalityState.any());
                ApplicationManager.getApplication().invokeLater(() -> { for (int id : new int[]{java.awt.event.KeyEvent.KEY_PRESSED, java.awt.event.KeyEvent.KEY_RELEASED}) found[0].dispatchEvent(new java.awt.event.KeyEvent(found[0], id, System.currentTimeMillis(), 0, java.awt.event.KeyEvent.VK_ENTER, '\n')); }, com.intellij.openapi.application.ModalityState.any());
                Thread.sleep(2500);
                onScreen(() -> say("opened " + FileEditorManager.getInstance(project).getSelectedFiles()[0].getName()));
            }
            // Follows the link of the Run window with this text, and checks what is at the caret then
            case "follow" -> { String[] p = text.split(" ", 2); boolean[] done = {false};
                for (int i = 0; !done[0]; i++) { if (i > 300) throw new IllegalStateException("No link " + p[0]); Thread.sleep(100);
                    onScreen(() -> { for (var d : com.intellij.execution.ui.RunContentManager.getInstance(project).getAllDescriptors()) if (!done[0] && d.getExecutionConsole() instanceof com.intellij.execution.impl.ConsoleViewImpl c && c.getEditor() != null) {
                        c.flushDeferredText(); var doc = c.getEditor().getDocument(); int at = doc.getText().indexOf(p[0]); if (at < 0) continue;
                        var link = com.intellij.execution.impl.EditorHyperlinkSupport.get(c.getEditor()).getHyperlinkAt(at + 1); if (link == null) continue;
                        say("console: " + doc.getText().replace("\n", " / ")); link.navigate(project); done[0] = true; } }); }
                Thread.sleep(1500);
                onScreen(() -> { Editor e = editor(); String rest = e.getDocument().getText().substring(e.getCaretModel().getOffset()); say("the link leads to: " + rest.split("\n")[0]);
                    if (!rest.startsWith(p[1])) throw new IllegalStateException("The link leads to " + rest); }); }
            // Waits until the text of the test console has this
            case "console" -> { for (int i = 0; ; i++) { String[] all = {""}; onScreen(() -> { for (var d : com.intellij.execution.ui.RunContentManager.getInstance(project).getAllDescriptors()) all[0] = allText(d.getComponent()); });
                if (all[0].contains(text)) { say("console has " + text); break; } if (i > 600) throw new IllegalStateException("No " + text + " in " + all[0]); Thread.sleep(50); } }
            case "tests" -> { for (int i = 0; i < 600; i++) { boolean[] busy = {false}; onScreen(() -> { for (var d : com.intellij.execution.ui.RunContentManager.getInstance(project).getAllDescriptors()) busy[0] |= !d.getProcessHandler().isProcessTerminated(); }); if (!busy[0]) break; Thread.sleep(100); }
                Thread.sleep(1500);
                onScreen(() -> { for (var d : com.intellij.execution.ui.RunContentManager.getInstance(project).getAllDescriptors()) { JTree t = find(d.getComponent(), JTree.class, x -> true); if (t == null) { say("no tree in " + d.getDisplayName()); continue; }
                    for (int r = 0; r < t.getRowCount(); r++) t.expandRow(r); for (int r = 0; r < t.getRowCount(); r++) say(d.getDisplayName() + " row " + t.getPathForRow(r).getLastPathComponent()); } }); }
            // The modules of all open projects, and whether a file belongs to one. Also saves all
            case "modules" -> onScreen(() -> {
                for (var open : com.intellij.openapi.project.ProjectManager.getInstance().getOpenProjects()) {
                    String all = "";
                    for (var module : com.intellij.openapi.module.ModuleManager.getInstance(open).getModules()) all += module.getName() + " " + java.util.Arrays.toString(com.intellij.openapi.roots.ModuleRootManager.getInstance(module).getContentRootUrls()) + " ";
                    for (var file : FileEditorManager.getInstance(open).getOpenFiles()) all += file.getName() + (com.intellij.openapi.roots.ProjectFileIndex.getInstance(open).isInContent(file) ? " is" : " is not") + " in the project ";
                    say("project " + open.getName() + ": " + all);
                    open.save();
                }
            });
            // Without the question whether a project opens in this window
            case "windows" -> onScreen(() -> com.intellij.ide.GeneralSettings.getInstance().setConfirmOpenNewProject(com.intellij.ide.GeneralSettings.OPEN_PROJECT_NEW_WINDOW));
            case "end" -> onScreen(() -> editor().getCaretModel().moveToOffset(editor().getDocument().getTextLength()));
            case "save" -> onScreen(() -> FileDocumentManager.getInstance().saveAllDocuments());
            case "snap" -> ApplicationManager.getApplication().invokeAndWait(() -> write(paint(), out.resolve(text + ".png").toFile()), com.intellij.openapi.application.ModalityState.any());
            case "record" -> onScreen(() -> {
                start = System.nanoTime();
                // The name says when it was, since painting may take longer than there is time for
                recorder = new Timer(FRAME, event -> {
                    long now = milliseconds();
                    write(paint(), out.resolve(String.format("frame%07d.png", now)).toFile());
                    sayRed(now);
                });
                recorder.start();
            });
            case "choose" -> onScreen(() -> { // The selected line of the list that is open, as Enter does
                // A hint of the editor may be open too
                for (var popup : com.intellij.openapi.ui.popup.StackingPopupDispatcher.getInstance().getPopupStream().toList()) {
                    if (popup instanceof com.intellij.ui.popup.list.ListPopupImpl list) {
                        if (!text.isEmpty()) {
                            var lines = list.getListStep().getValues().stream().map(value -> ((com.intellij.openapi.ui.popup.ListPopupStep<Object>) list.getListStep()).getTextFor(value)).toList();
                            int found = text.matches("#\\d+") ? Integer.parseInt(text.substring(1)) - 1 : java.util.stream.IntStream.range(0, lines.size()).filter(i -> lines.get(i).contains(text)).findFirst().orElseThrow(() -> new IllegalStateException("The list has only " + lines));
                            System.out.println("Chosen from " + lines);
                            list.getList().setSelectedIndex(found);
                        }
                        list.handleSelect(true);
                        return;
                    }
                    var list = popup instanceof com.intellij.ui.popup.AbstractPopup p ? com.intellij.util.ui.UIUtil.findComponentOfType(p.getComponent(), javax.swing.JList.class) : null;
                    // The line with this text, or `#3` for the third, or the selected one
                    if (list != null && text.matches("#\\d+")) list.setSelectedIndex(Integer.parseInt(text.substring(1)) - 1);
                    else if (list != null && !text.isEmpty()) select(list, text);
                    var enter = list == null ? null : list.getActionForKeyStroke(javax.swing.KeyStroke.getKeyStroke("ENTER"));
                    if (enter != null) { enter.actionPerformed(new java.awt.event.ActionEvent(list, java.awt.event.ActionEvent.ACTION_PERFORMED, "enter")); return; }
                }
                throw new IllegalStateException("No list is open");
            });
            case "stop" -> onScreen(() -> recorder.stop());
            default -> throw new IllegalStateException("What is " + command + "?");
        }
    }

    private static <T> void select(JList<T> list, String text) {
        for (int i = 0; i < list.getModel().getSize(); i++) {
            var line = list.getCellRenderer().getListCellRendererComponent(list, list.getModel().getElementAt(i), i, false, false);
            if (line instanceof JLabel label && String.valueOf(label.getText()).contains(text)) { list.setSelectedIndex(i); return; }
        }
        throw new IllegalStateException("The list has no " + text);
    }

    private volatile long began;
    private void say(String what) { try { Files.writeString(out.resolve("said.txt"), what + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); } catch (Exception e) { throw new RuntimeException(e); } }
    private static JDialog dialog(String title) { JDialog top = null; for (Window w : Window.getWindows()) if (w.isShowing() && w instanceof JDialog d && d.isModal() && String.valueOf(d.getTitle()).contains(title)) top = d; return top; }
    private void inDialog(java.util.function.Consumer<JDialog> action) { JDialog d = dialog(""); if (d == null) throw new IllegalStateException("No dialog"); ApplicationManager.getApplication().invokeAndWait(() -> action.accept(d), com.intellij.openapi.application.ModalityState.stateForComponent(d)); }
    private static <T> T find(Container parent, Class<T> type, java.util.function.Predicate<T> accepts) { for (var c : parent.getComponents()) { if (type.isInstance(c) && accepts.test(type.cast(c))) return type.cast(c); if (c instanceof Container in) { T f = find(in, type, accepts); if (f != null) return f; } } return null; }
    private static String allText(Container parent) { String all = ""; for (var c : parent.getComponents()) { if (c instanceof com.intellij.openapi.editor.impl.EditorComponentImpl e) all += e.getEditor().getDocument().getText(); else if (c instanceof Container in) all += allText(in); } return all; }
    private static String texts(Container parent) { String all = ""; for (var c : parent.getComponents()) { if (c instanceof JTextComponent t) all += t.getText().replaceAll("<[^>]*>|\\s+", " ") + " | "; else if (c instanceof JLabel l && l.getText() != null) all += l.getText() + " | "; else if (c instanceof JButton b) all += "[" + b.getText() + "] "; if (c instanceof JTree t) for (int i = 0; i < Math.min(12, t.getRowCount()); i++) all += t.getPathForRow(i).getLastPathComponent() + " | "; if (c instanceof Container in) all += texts(in); } return all; }

    /** What a list shows in one of its lines. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String line(JList list, int index) {
        var shown = list.getCellRenderer().getListCellRendererComponent(list, list.getModel().getElementAt(index), index, false, false);
        var box = new javax.swing.JPanel();
        box.add(shown);
        return texts(box) + (shown instanceof com.intellij.ui.SimpleColoredComponent colored ? colored.getCharSequence(false) : "");
    }

    private long milliseconds() {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private void write(BufferedImage image, File file) {
        writer.submit(() -> {
            try {
                if (!ImageIO.write(image, "png", file)) unwritten = file.toString();
            } catch (Throwable problem) {
                unwritten = file + ": " + problem;
            }
        });
    }

    private String red = "";

    /** Code that is red while somebody writes it looks bad in a demo, so this says what is, and since when. */
    private void sayRed(long now) {
        // No file is open for a moment while the editor changes to another one
        if (FileEditorManager.getInstance(project).getSelectedTextEditor() == null) return;
        var found = new StringBuilder();
        for (var shown : DocumentMarkupModel.forDocument(editor().getDocument(), project, true).getAllHighlighters()) {
            var info = com.intellij.codeInsight.daemon.impl.HighlightInfo.fromRangeHighlighter(shown);
            if (info == null || info.getSeverity() != com.intellij.lang.annotation.HighlightSeverity.ERROR || !shown.isValid()) continue;
            var document = editor().getDocument();
            String text = document.getText(new com.intellij.openapi.util.TextRange(shown.getStartOffset(), shown.getEndOffset())).replace("\n", "\\n");
            found.append(" [").append(text, 0, Math.min(40, text.length())).append("] ").append(String.valueOf(info.getDescription()).lines().findFirst().orElse("")).append(';');
        }
        if (found.toString().equals(red)) return;
        red = found.toString();
        say(String.format("red at %.1f s:%s", now / 1000.0, red.isEmpty() ? " none" : red));
    }

    /** The window, and all that is in windows of its own above it, such as the list of completion. */
    private BufferedImage paint() {
        for (var shown : NotificationsManager.getNotificationsManager().getNotificationsOfType(Notification.class, project)) shown.expire();
        for (var shown : NotificationsManager.getNotificationsManager().getNotificationsOfType(Notification.class, null)) shown.expire();
        var content = frame.getRootPane();
        hideLicense(content);
        var image = new BufferedImage(content.getWidth() * scale, content.getHeight() * scale, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.scale(scale, scale);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        content.paint(graphics);
        var origin = content.getLocationOnScreen();
        for (Window window : Window.getWindows()) {
            if (window == frame || !window.isShowing() || !(window instanceof RootPaneContainer container) || !SwingUtilities.isDescendingFrom(window, frame) && window.getOwner() != frame) continue;
            var part = container.getRootPane();
            var place = part.getLocationOnScreen();
            Graphics2D above = (Graphics2D) graphics.create();
            above.translate(place.x - origin.x, place.y - origin.y);
            above.clipRect(0, 0, part.getWidth(), part.getHeight());
            part.paint(above);
            above.dispose();
        }
        graphics.dispose();
        return image;
    }
}
