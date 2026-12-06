package repomonitor;

import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.function.Consumer;

/** The "Guide" window: setup steps and what everything on screen means. Opened from the app or with F1. */
final class Guide {

    static final String TOKEN_URL = "https://github.com/settings/personal-access-tokens/new";
    static final String CONSOLE_URL = "https://platform.claude.com";

    /** Tabs, in order. */
    enum Topic { START, SETUP, RESULTS, MORE }

    private final Consumer<String> openUrl;
    private final Runnable showTokenSteps;
    private Stage stage;
    private TabPane tabs;

    Guide(Consumer<String> openUrl, Runnable showTokenSteps) {
        this.openUrl = openUrl;
        this.showTokenSteps = showTokenSteps;
    }

    /** Shows the window (one at a time) on the given topic. */
    void show(Window owner, Topic topic) {
        if (stage == null) build(owner);
        tabs.getSelectionModel().select(topic.ordinal());
        stage.show();
        stage.toFront();
    }

    private void build(Window owner) {
        tabs = new TabPane(
                tab("Getting started", gettingStarted()),
                tab("Setup", setup()),
                tab("Reading the results", results()),
                tab("History & tips", more()));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getStyleClass().add("guide");

        stage = new Stage();
        stage.initOwner(owner);
        stage.initModality(Modality.NONE);   // keep it open beside the app while you follow the steps
        stage.setTitle("Repo Health Monitor — Guide");
        Scene scene = new Scene(tabs, 640, 600);
        scene.getStylesheets().add(Theme.stylesheet());
        stage.setScene(scene);
    }

    // ---------- pages ----------

    private Node gettingStarted() {
        return page(
                title("What this app does"),
                text("It checks GitHub repositories and tells you which ones nobody is looking after anymore. "
                        + "A repository is stale when no person has done any upkeep for a number of months "
                        + "you choose: no commit, release, merged pull request, or reply from a maintainer. "
                        + "Activity by bots (such as Dependabot) does not count."),
                text("Use it to spot libraries you depend on that have gone quiet, or to review the "
                        + "repositories of your own organization."),
                title("Your first check, in four steps"),
                step("1", "List the repositories to check",
                        "Type them in the box on the left, one per line. Three forms work:\n"
                        + "  • owner/name, for example psf/requests\n"
                        + "  • a link, for example https://github.com/psf/requests\n"
                        + "  • owner/*, every repository of a user or organization, for example pallets/*\n"
                        + "Not sure what to try? Click \"Try an example\" on the welcome screen."),
                step("2", "Paste a GitHub token",
                        "GitHub only lets the app ask a few questions an hour without one. A token is free, "
                        + "takes a minute to create, and only needs read access. See the Setup tab."),
                step("3", "Choose when a repository counts as stale",
                        "6 months suits most projects. Use 12 or more for mature libraries that rarely "
                        + "need changes."),
                step("4", "Click \"Check repositories\"",
                        "Results appear row by row. Click a row to see the details below the table. "
                        + "Cancel stops a long check."),
                title("Optional extras"),
                text("• Ask Claude to judge stale repos: Claude reads the activity of each stale repository "
                        + "and says whether it looks abandoned, finished, or just slow. Needs an Anthropic "
                        + "account (see Setup) and costs a little per stale repository.\n"
                        + "• Suggest active forks: for a stale repository, finds a copy (fork) where "
                        + "people still work, which may be a replacement. Free; on by default."));
    }

    private Node setup() {
        Hyperlink tokenLink = link("Create a GitHub token on github.com ↗", TOKEN_URL);
        Button tokenSteps = new Button("Show the token steps");
        tokenSteps.getStyleClass().add("secondary");
        tokenSteps.setOnAction(e -> showTokenSteps.run());
        return page(
                title("GitHub token (needed)"),
                text("The token lets the app read repositories through GitHub's API: 5,000 requests an hour "
                        + "instead of 60. Checking one repository takes about 6 requests, so a token is needed "
                        + "for more than a handful."),
                text("Create a fine-grained token with read-only access to public repositories (or to the "
                        + "private ones you want to check). It needs no other permissions. Paste it into the "
                        + "GitHub token field."),
                new HBox(12, tokenLink, tokenSteps),
                title("Claude (optional)"),
                text("Claude adds a verdict to each stale repository: ABANDONED, FINISHED or SLOW-MOVING, "
                        + "with two or three sentences of reasons. It is only asked about stale repositories, "
                        + "and each answer is billed to your Anthropic account."),
                text("To use it, do one of these:\n"
                        + "  • Paste an API key from the Claude Console into the Anthropic API key field, or\n"
                        + "  • Sign in once with Anthropic's \"ant auth login\" command, or set the "
                        + "ANTHROPIC_API_KEY environment variable, and leave the field empty."),
                link("Open the Claude Console ↗", CONSOLE_URL),
                text("Don't want it? Untick \"Ask Claude to judge stale repos\". Everything else works without it. "
                        + "If the sign-in fails, the app stops asking Claude for the rest of that check and "
                        + "says why in the status bar."),
                title("Keeping your keys"),
                text("Tick \"Remember keys on this computer\" to keep the GitHub token and Anthropic key "
                        + "between sessions. They are saved in your user profile on this computer (on Windows, "
                        + "the registry), never in a file in this project, and are only sent to GitHub and "
                        + "Anthropic. Untick it and run a check to forget them."));
    }

    private Node results() {
        return page(
                title("The table"),
                term("Status", "Active: a person did upkeep within your window. Stale: nobody did. "
                        + "Archived: the owner made it read-only on GitHub, so no more changes are expected. "
                        + "Error: it could not be checked; select the row to see why."),
                term("Change", "Compared with the previous check of the same repository. New: first time "
                        + "checked. Newly stale: was active, now stale. Recovered: was stale, now active. "
                        + "New error: could be checked before, not now. Empty: nothing changed."),
                term("Last upkeep, Days ago, From", "The most recent sign that a person looked after the "
                        + "repository, how long ago that was, and what it was: a commit, release, merged PR "
                        + "or maintainer comment."),
                term("AI verdict", "Claude's reading of a stale repository. ABANDONED: problems pile up "
                        + "with no replies. FINISHED: quiet, but little seems left to do. SLOW-MOVING: "
                        + "occasional upkeep still happens. \"unavailable\" means the request failed; the "
                        + "details say why."),
                term("Active fork", "A fork of a stale repository where people still work: pushed to "
                        + "recently, with commits the original lacks and at least a few stars. Hover over "
                        + "it for details."),
                title("The cards above the table"),
                text("They count the repositories in the current results: how many were checked, active, "
                        + "stale, could not be checked, and changed since the previous check."),
                title("The details panel"),
                text("Click a row to see everything the app found: each kind of upkeep and when it last "
                        + "happened, recent commits and issues, Claude's assessment, active forks, and the "
                        + "repository's status in earlier checks. Use \"Open on GitHub\" or the fork link to "
                        + "open them in your browser."),
                title("Filtering and saving"),
                text("• Type in the filter box to find repositories by name.\n"
                        + "• \"Show stale only\" hides active repositories and errors.\n"
                        + "• \"Show changes only\" shows what changed since the previous check.\n"
                        + "• \"Save as CSV…\" saves the rows currently shown, for Excel or another "
                        + "spreadsheet.\n"
                        + "• \"Clear history…\" deletes the saved checks and clears the table."));
    }

    private Node more() {
        return page(
                title("History"),
                text("Each finished check is saved (the last 30), in a folder in your user profile. "
                        + "That is how the Change column knows what changed. The app opens showing the last "
                        + "check; click \"Check repositories\" to refresh it. A cancelled check is not "
                        + "saved."),
                text("To start over, click \"Clear history…\" above the results (next to \"Save as CSV…\"). "
                        + "After you confirm, it deletes the saved checks and clears the table. Your repository "
                        + "list, token, key and settings are kept."),
                title("Large checks"),
                text("owner/* can expand to hundreds of repositories. A check covers at most 300 at a time, "
                        + "four at once. If GitHub asks the app to slow down, it pauses and retries by itself; "
                        + "the status bar says so. If your hourly allowance runs out, the remaining "
                        + "repositories are skipped and show when it resets."),
                title("Shortcuts"),
                term("Ctrl+Enter", "in the repository list: run a check"),
                term("Enter", "in the token field: run a check"),
                term("Double-click a row", "open the repository on GitHub"),
                term("Right-click a row", "open it or its active fork, or copy its name or report"),
                term("F1", "open this guide"),
                title("Beyond the app"),
                text("The same check runs from the command line and as a weekly GitHub Actions workflow "
                        + "that notifies you when something gets worse. The README in the project explains "
                        + "both."));
    }

    // ---------- building blocks ----------

    private static Tab tab(String name, Node content) {
        return new Tab(name, content);
    }

    private static Node page(Node... nodes) {
        VBox box = new VBox(10, nodes);
        box.setPadding(new Insets(18, 22, 22, 22));
        box.getStyleClass().add("guide-page");
        ScrollPane scroll = new ScrollPane(box);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("guide-scroll");
        return scroll;
    }

    private static Label title(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("guide-title");
        return l;
    }

    private static Label text(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        l.getStyleClass().add("guide-text");
        return l;
    }

    /** A numbered step: big number on the left, heading and explanation on the right. */
    private static Node step(String number, String heading, String body) {
        Label n = new Label(number);
        n.getStyleClass().add("guide-step-number");
        n.setMinWidth(Region.USE_PREF_SIZE);
        Label h = new Label(heading);
        h.getStyleClass().add("guide-step-title");
        VBox right = new VBox(2, h, text(body));
        HBox row = new HBox(12, n, right);
        return row;
    }

    /** A term and its meaning, e.g. "Status" and what each status means. */
    private static Node term(String name, String meaning) {
        Label t = new Label(name);
        t.getStyleClass().add("guide-term");
        return new VBox(1, t, text(meaning));
    }

    private Hyperlink link(String text, String url) {
        Hyperlink h = new Hyperlink(text);
        h.setOnAction(e -> openUrl.accept(url));
        return h;
    }
}
