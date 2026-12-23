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
        frame.setSize(width, height);
        for (String id : ToolWindowManager.getInstance(project).getToolWindowIds()) ToolWindowManager.getInstance(project).getToolWindow(id).hide();
        for (var file : FileEditorManager.getInstance(project).getOpenFiles()) FileEditorManager.getInstance(project).closeFile(file);
    }

    /** What the IDE says about its license isn't about the plugin. */
    private static void hideLicense(Container parent) {
        for (var child : parent.getComponents()) {
            if (child.getClass().getName().contains("BalloonImpl") || child.getAccessibleContext() != null && String.valueOf(child.getAccessibleContext().getAccessibleName()).endsWith("Trial")) child.setVisible(false);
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
                    Thread.sleep(90);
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
            case "listed" -> onScreen(() -> {
                if (LookupManager.getActiveLookup(editor()) == null) throw new IllegalStateException("No completion is shown. Has the editor the focus? " + editor().getContentComponent().hasFocus() + ", " + frame.isActive());
            });
            case "error" -> onScreen(() -> {
                for (var shown : DocumentMarkupModel.forDocument(editor().getDocument(), project, true).getAllHighlighters()) {
                    if (HighlightInfo.fromRangeHighlighter(shown) instanceof HighlightInfo info && info.getSeverity() == HighlightSeverity.ERROR && info.getDescription().contains(text)) return;
                }
                throw new IllegalStateException("There is no error " + text);
            });
            case "save" -> onScreen(() -> FileDocumentManager.getInstance().saveAllDocuments());
            case "snap" -> onScreen(() -> write(paint(), out.resolve(text + ".png").toFile()));
            case "record" -> onScreen(() -> {
                start = System.nanoTime();
                // The name says when it was, since painting may take longer than there is time for
                recorder = new Timer(FRAME, event -> {
                    long now = milliseconds();
                    write(paint(), out.resolve(String.format("frame%07d.png", now)).toFile());
                });
                recorder.start();
            });
            case "stop" -> onScreen(() -> recorder.stop());
            default -> throw new IllegalStateException("What is " + command + "?");
        }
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
