package repomonitor;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.prefs.Preferences;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

/** JavaFX front end for the repo health monitor. */
public class App extends Application {

    /** One table row, live or restored from history. Properties change only on the JavaFX thread. */
    static class Row {
        final String key;                 // the name used for history (as typed, or as listed for owner/*)
        final OffsetDateTime checkedAt;
        boolean stale;
        boolean failed;
        String description = "";
        String error = "";
        final SimpleStringProperty repo = new SimpleStringProperty();
        final SimpleStringProperty lastActivity = new SimpleStringProperty("");
        final SimpleStringProperty source = new SimpleStringProperty("");
        final SimpleStringProperty days = new SimpleStringProperty("");
        final SimpleStringProperty status = new SimpleStringProperty("");
        final SimpleStringProperty verdict = new SimpleStringProperty("");
        final SimpleStringProperty change = new SimpleStringProperty("");
        final SimpleStringProperty fork = new SimpleStringProperty("");       // best active fork, "" if none
        final SimpleStringProperty pkg = new SimpleStringProperty("");        // dependencies from Load dependencies, "" if none
        final SimpleStringProperty warnings = new SimpleStringProperty("");   // their deprecation/vulnerability warnings
        List<String> warningLines = List.of();                                  // the same, one per line for the detail panel
        String forkNote = "";
        final SimpleStringProperty detail = new SimpleStringProperty("");

        Row(History.Entry e, OffsetDateTime checkedAt) {
            this.key = e.repo();
            this.checkedAt = checkedAt;
            repo.set(e.repo());
            warnings.set(e.warnings());   // not in update(): a live result has none, they come from the mapping
            warningLines = Dependencies.warningLines(e.warnings());
            update(e);
        }

        /** Live result, before or after the AI assessment. */
        Row(Checker.Result r, OffsetDateTime checkedAt) {
            this(History.entryOf(r), checkedAt);
        }

        void update(History.Entry e) {
            stale = e.stale();
            failed = e.failed();
            description = e.description();
            error = e.error();
            lastActivity.set(e.lastUpkeep());
            source.set(e.from());
            long d = e.daysAgo();
            days.set(d < 0 ? "" : Long.toString(d));
            status.set(failed ? "Error" : e.archived() ? "Archived" : stale ? "Stale" : "Active");
            verdict.set(e.verdict());
            fork.set(e.fork());
            forkNote = e.forkNote();
            detail.set(e.detail());
        }

        History.Entry entry() {
            return new History.Entry(key, failed ? "error" : stale ? "stale" : "active",
                    status.get().equals("Archived"), lastActivity.get(), source.get(), description,
                    verdict.get(), error, detail.get(), fork.get(), forkNote, warnings.get());
        }

        boolean stale() { return stale; }
        boolean error() { return failed; }
        boolean changed() { return !change.get().isEmpty() && !change.get().equals(History.Change.FIRST_CHECK.label); }
    }

    // Saved in the operating system's per-user store (registry on Windows, plist on macOS, ~/.java on Linux),
    // so the token never appears in the source code or in git.
    private static final Preferences PREFS = Preferences.userNodeForPackage(App.class);
    private static final String TOKEN_KEY = "github_token";
    private static final String ANTHROPIC_KEY = "anthropic_api_key";
    private static final String REPOS_KEY = "last_repos";
    private static final String MONTHS_KEY = "stale_months";
    private static final String AI_KEY = "ask_claude";
    private static final String FIND_FORKS_KEY = "find_active_forks";
    private static final String TOKEN_URL = "https://github.com/settings/personal-access-tokens/new";

    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private Dependencies.Mapping npm;   // from the last Load dependencies, null if none
    private String npmEcosystem = "";   // "npm" or "maven", for that mapping
    private boolean npmLookupRunning;  // FX thread only
    private final History history = History.forUser();
    private List<History.Run> runs = new ArrayList<>();   // saved runs, newest first
    private final FilteredList<Row> filtered = new FilteredList<>(rows);
    private TableView<Row> table;
    private Stage stage;

    // detail panel
    private final Label detailTitle = new Label("No repository selected");
    private final Hyperlink detailLink = new Hyperlink("Open on GitHub ↗");
    private final Hyperlink detailFork = new Hyperlink();   // "Active fork: owner/name · 3 commits ahead ... ↗"
    private final Label detailStatus = new Label();
    private final Label detailVerdict = new Label();
    private final Label detailSource = new Label();
    private final Label detailHistory = new Label();
    private final Label detailWarnings = new Label();   // the selected repo's warnings in full, one package per line
    private final TextArea detailText = new TextArea();

    // summary cards
    private final Label checkedValue = new Label("0");
    private final Label activeValue = new Label("0");
    private final Label staleValue = new Label("0");
    private final Label errorValue = new Label("0");
    private final Label changedValue = new Label("0");

    private Task<Checker.Report> running;
    private Label status;
    private ProgressBar progress;   // shared by checks and dependency lookups
    private Guide guide;   // created in start(), once the app can open links

    /** Filled in by "Try an example": a mix of active and stale repos, one with an active fork. */
    private static final String EXAMPLE_REPOS = String.join("\n",
            "psf/requests", "pallets/click", "request/request", "moment/moment", "octocat/Hello-World");

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        this.guide = new Guide(url -> getHostServices().showDocument(url), this::showTokenHelp);

        // ---------- sidebar: inputs ----------
        Label title = new Label("Repo Health Monitor");
        title.getStyleClass().add("app-title");
        Label subtitle = new Label("Find repos nobody is looking after.");
        subtitle.getStyleClass().add("app-subtitle");
        Button guideButton = new Button("? Guide");
        guideButton.getStyleClass().addAll("secondary", "guide-button");
        guideButton.setTooltip(tip("Setup steps and what everything on screen means. Shortcut: F1."));
        guideButton.setOnAction(e -> guide.show(stage, Guide.Topic.START));
        HBox titleRow = new HBox(8, title, spacer(), guideButton);
        titleRow.setAlignment(Pos.CENTER_LEFT);

        TextArea repoInput = new TextArea(PREFS.get(REPOS_KEY, ""));
        repoInput.setPromptText("owner/repo\nhttps://github.com/owner/repo\nmy-org/*   (every repo of an org or user)");
        repoInput.setPrefRowCount(7);
        repoInput.setTooltip(tip("The repositories to check, one per line: owner/name (psf/requests), "
                + "a github.com link, or owner/* for every repository of a user or organization."));
        repoInput.setWrapText(false);
        VBox.setVgrow(repoInput, Priority.ALWAYS);
        Hyperlink loadFile = smallLink("Load from file…");
        loadFile.setOnAction(e -> loadReposFromFile(repoInput));
        loadFile.setTooltip(tip("Add the repositories listed in a text file (one per line; lines starting "
                + "with # are ignored), such as repos.txt from this project."));
        Hyperlink loadNpm = smallLink("Load dependencies…");
        loadNpm.setOnAction(e -> loadNpmPackages(repoInput));
        loadNpm.setTooltip(tip("Check the GitHub repos behind a project's dependencies: package.json, requirements.txt, "
                + "pyproject.toml, Pipfile, pom.xml, build.gradle(.kts), libs.versions.toml, go.mod, Cargo.toml, Gemfile, composer.json, *.csproj, packages.config or pubspec.yaml."));
        HBox repoHeader = new HBox(6, stepHeader("1", "REPOSITORIES TO CHECK", false), spacer(), loadNpm, loadFile);
        repoHeader.setAlignment(Pos.BOTTOM_LEFT);
        Label repoHint = hint("One per line. Use owner/* to check every repository of a user or organization.");

        PasswordField tokenField = new PasswordField();
        tokenField.setPromptText("Paste your GitHub token here");
        tokenField.setTooltip(tip("Needed: lets the app read repositories through GitHub (5,000 requests an "
                + "hour instead of 60). Read-only access is enough. Click \"How do I get one?\" for the steps."));
        String saved = PREFS.get(TOKEN_KEY, "");
        String env = System.getenv("GITHUB_TOKEN");
        tokenField.setText(env != null && !env.isBlank() ? env.strip() : saved);
        CheckBox rememberBox = new CheckBox("Remember keys on this computer");
        rememberBox.setSelected(!saved.isEmpty());
        rememberBox.setTooltip(tip("Keeps the GitHub token and Anthropic key in your user profile on this "
                + "computer, so you don't paste them again. Untick and run a check to forget them."));
        Hyperlink tokenHelp = smallLink("How do I get one?");
        tokenHelp.setOnAction(e -> showTokenHelp());
        tokenHelp.setTooltip(tip("Step-by-step instructions for creating a free, read-only token."));
        HBox tokenHeader = new HBox(stepHeader("2", "GITHUB TOKEN", false), spacer(), tokenHelp);
        tokenHeader.setAlignment(Pos.BOTTOM_LEFT);

        Spinner<Integer> months = new Spinner<>(1, 120, Math.max(1, Math.min(120, PREFS.getInt(MONTHS_KEY, 6))));
        months.setEditable(true);
        months.setPrefWidth(84);
        months.setTooltip(tip("A repository is stale when no person has done any upkeep for this many months. "
                + "6 suits most projects; use 12 or more for mature libraries that rarely change."));
        Label monthsUnit = new Label("months without upkeep");
        HBox monthsRow = new HBox(8, months, monthsUnit);
        monthsRow.setAlignment(Pos.CENTER_LEFT);
        Label monthsHint = hint("Upkeep = a commit, release, merged PR or maintainer reply by a person. "
                + "Bot activity does not count.");

        CheckBox aiBox = new CheckBox("Ask Claude to judge stale repos");
        aiBox.setTooltip(tip("Optional. For each stale repo, Claude reads its activity and says whether it looks "
                + "ABANDONED, FINISHED or SLOW-MOVING, and why. Needs an Anthropic account; each answer costs "
                + "a little. Active repos are never sent."));
        aiBox.setSelected(PREFS.getBoolean(AI_KEY, true));
        PasswordField anthropicField = new PasswordField();
        anthropicField.setPromptText("Anthropic API key (optional)");
        anthropicField.setTooltip(tip("Paste a key from the Claude Console, or leave this empty if you signed in "
                + "with \"ant auth login\" or set ANTHROPIC_API_KEY. See Guide > Setup."));
        anthropicField.setText(PREFS.get(ANTHROPIC_KEY, ""));
        Label anthropicHint = hint("Leave empty to use your \"ant auth login\" sign-in or ANTHROPIC_API_KEY. "
                + "Claude Opus 5.5, billed to your Anthropic account.");
        anthropicField.disableProperty().bind(aiBox.selectedProperty().not());
        anthropicHint.disableProperty().bind(aiBox.selectedProperty().not());
        CheckBox findForksBox = new CheckBox("Suggest active forks of stale repos");
        findForksBox.setTooltip(tip("For each stale repo, look for a fork where people still work: a possible "
                + "replacement. Free; uses a few extra GitHub requests per stale repo."));
        findForksBox.setSelected(PREFS.getBoolean(FIND_FORKS_KEY, true));
        CheckBox forksBox = new CheckBox("owner/* scans: include forks");
        forksBox.setTooltip(tip("When you check a whole user or organization with owner/*, also check its "
                + "repositories that are forks of other projects. Off: forks are skipped."));
        CheckBox archivedBox = new CheckBox("owner/* scans: include archived repos");
        archivedBox.setTooltip(tip("When you check a whole user or organization with owner/*, also check "
                + "repositories the owner archived (made read-only). Off: they are skipped."));
        Label historyRow = hint("The last " + History.KEEP + " checks are saved on this computer to show what "
                + "changed. \"Clear history\u2026\" above the results deletes them.");

        Button run = new Button("Check repositories");
        run.getStyleClass().add("primary");
        run.setMaxWidth(Double.MAX_VALUE);
        run.setDefaultButton(true);   // Enter in the token field starts a check
        run.setTooltip(tip("Checks every repository in the list now. Results appear as they arrive; Cancel "
                + "(bottom right) stops a long check. Shortcut: Ctrl+Enter in the list."));
        Label runHint = hint("Ctrl+Enter in the repository list also runs a check.");

        status = new Label("Ready. New here? Click \"? Guide\" at the top left for a short setup.");
        status.getStyleClass().add("status-text");

        repoInput.addEventFilter(KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.ENTER && e.isShortcutDown()) {
                run.fire();
                e.consume();
            }
        });

        VBox sidebar = new VBox(
                titleRow, subtitle,
                repoHeader, repoInput, repoHint,
                tokenHeader, tokenField, rememberBox,
                stepHeader("3", "STALE AFTER", false), monthsRow, monthsHint,
                stepHeader("4", "CHECK", false), run, runHint,
                gap(6), stepHeader("+", "OPTIONAL EXTRAS", true),
                aiBox, anthropicField, anthropicHint, findForksBox, forksBox, archivedBox, historyRow);
        sidebar.getStyleClass().add("sidebar");
        sidebar.setPrefWidth(310);
        sidebar.setMinWidth(260);

        // ---------- summary cards ----------
        HBox cards = new HBox(10,
                card(checkedValue, "Checked", null, "Repositories in these results."),
                card(activeValue, "Active", "card-active",
                        "A person did upkeep (commit, release, merged PR or maintainer reply) within your window."),
                card(staleValue, "Stale", "card-stale", "No upkeep by a person within your window. Bots don't count."),
                card(errorValue, "Could not check", "card-error",
                        "GitHub refused, or the repository was not found. Click the row to see why."),
                card(changedValue, "Changed since last check", "card-changed",
                        "Newly stale, recovered, or a new error compared with the previous check. "
                        + "\"Show changes only\" lists them."));
        rows.addListener((ListChangeListener<Row>) c -> updateCounts());

        // ---------- toolbar: search, filter, export ----------
        TextField search = new TextField();
        search.setPromptText("Filter by repository name…");
        search.setTooltip(tip("Shows only repositories whose name contains this text."));
        search.setPrefWidth(240);
        ToggleButton staleOnly = new ToggleButton("Show stale only");
        staleOnly.setTooltip(tip("Click to hide active repositories and errors; click again to show everything."));
        ToggleButton changesOnly = new ToggleButton("Show changes only");
        changesOnly.setTooltip(tip("Click to show only repositories whose status changed since the previous "
                + "check; click again to show everything."));
        Runnable refilter = () -> {
            String q = search.getText().strip().toLowerCase(Locale.ROOT);
            boolean onlyStale = staleOnly.isSelected();
            boolean onlyChanged = changesOnly.isSelected();
            filtered.setPredicate(r -> (!onlyStale || r.stale()) && (!onlyChanged || r.changed())
                    && (q.isEmpty() || r.repo.get().toLowerCase(Locale.ROOT).contains(q)));
        };
        search.textProperty().addListener((o, a, b) -> refilter.run());
        staleOnly.selectedProperty().addListener((o, a, b) -> refilter.run());
        changesOnly.selectedProperty().addListener((o, a, b) -> refilter.run());
        Button export = new Button("Save as CSV…");
        export.setTooltip(tip("Saves the rows shown in the table to a CSV file you can open in Excel or "
                + "another spreadsheet."));
        export.getStyleClass().add("secondary");
        export.setOnAction(e -> exportCsv());
        export.disableProperty().bind(javafx.beans.binding.Bindings.isEmpty(rows));
        Button clearButton = new Button("Clear history…");
        clearButton.getStyleClass().add("secondary");
        clearButton.setTooltip(tip("Deletes the saved checks from this computer and clears the results on screen. "
                + "Your repository list, token and settings are kept. Asks before deleting."));
        clearButton.setOnAction(e -> clearHistory());
        HBox toolbar = new HBox(8, search, staleOnly, changesOnly, spacer(), clearButton, export);
        toolbar.setAlignment(Pos.CENTER_LEFT);

        // ---------- table ----------
        table = new TableView<>();
        SortedList<Row> sorted = new SortedList<>(filtered);
        sorted.comparatorProperty().bind(table.comparatorProperty());
        table.setItems(sorted);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        TableColumn<Row, String> repoCol = col("Repository", 190, r -> r.repo);
        TableColumn<Row, String> pkgCol = col("Dependency", 150, r -> r.pkg);
        TableColumn<Row, String> statusCol = col("Status", 80, r -> r.status);
        statusCol.setCellFactory(c -> badgeCell());
        TableColumn<Row, String> lastCol = col("Last upkeep", 95, r -> r.lastActivity);
        TableColumn<Row, String> daysCol = col("Days ago", 75, r -> r.days);
        daysCol.setComparator(Comparator.comparingLong(App::daysValue));   // sort 9 before 10
        daysCol.getStyleClass().add("numeric");
        daysCol.setCellFactory(c -> {
            TableCell<Row, String> cell = new TableCell<>() {
                @Override
                protected void updateItem(String item, boolean empty) {
                    super.updateItem(item, empty);
                    setText(empty ? null : item);
                }
            };
            cell.getStyleClass().add("numeric");
            return cell;
        });
        TableColumn<Row, String> sourceCol = col("From", 150, r -> r.source);
        TableColumn<Row, String> verdictCol = col("AI verdict", 125, r -> r.verdict);
        verdictCol.setCellFactory(c -> badgeCell());
        TableColumn<Row, String> changeCol = col("Change", 105, r -> r.change);
        changeCol.setCellFactory(c -> badgeCell());
        TableColumn<Row, String> forkCol = col("Active fork", 150, r -> r.fork);
        TableColumn<Row, String> warningsCol = col("Warnings", 200, r -> r.warnings);
        table.getColumns().add(repoCol);
        table.getColumns().add(pkgCol);
        table.getColumns().add(statusCol);
        table.getColumns().add(changeCol);
        table.getColumns().add(warningsCol);   // early, so it shows at the default window size
        table.getColumns().add(lastCol);
        table.getColumns().add(daysCol);
        table.getColumns().add(sourceCol);
        table.getColumns().add(verdictCol);
        table.getColumns().add(forkCol);
        explain(warningsCol, "Deprecated by its author, or with known security vulnerabilities (from OSV.dev) in "
                + "the version you pin or in its newest release. Hover a cell to read it all.");
        warningsCol.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
                setTooltip(empty || item == null || item.isEmpty() ? null
                        : new javafx.scene.control.Tooltip(item.replace(" | ", "\n")));
            }
        });
        explain(pkgCol, "The project's dependencies that come from this repo (from Load dependencies…).");
        explain(repoCol, "The repository, as owner/name. Double-click a row to open it on GitHub.");
        explain(statusCol, "Active: a person did upkeep within your window. Stale: nobody did. "
                + "Archived: made read-only by its owner. Error: could not be checked (click the row for why).");
        explain(changeCol, "Compared with the previous check: New, Newly stale, Recovered or New error. "
                + "Empty means nothing changed.");
        explain(lastCol, "The date of the most recent upkeep by a person.");
        explain(daysCol, "Days since that upkeep.");
        explain(sourceCol, "What that upkeep was: a commit, release, merged PR or maintainer comment.");
        explain(verdictCol, "Claude's reading of a stale repo: ABANDONED, FINISHED or SLOW-MOVING. Only filled in "
                + "when \"Ask Claude\" is on.");
        explain(forkCol, "A fork of a stale repo where people still work: a possible replacement. "
                + "Right-click the row to open it.");
        // Names, badges and dates must stay readable; "From", the AI verdict and the fork give way.
        repoCol.setMinWidth(190);
        pkgCol.setMinWidth(150);
        statusCol.setMinWidth(100);   // fits the "Archived" badge
        changeCol.setMinWidth(105);
        lastCol.setMinWidth(114);   // header titles sit in a label (for the tooltip), which pads a little more
        daysCol.setMinWidth(90);
        verdictCol.setMinWidth(130);
        sourceCol.setPrefWidth(105);
        forkCol.setPrefWidth(140);
        forkCol.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty ? null : item);
                Row row = empty ? null : getTableRow().getItem();
                setTooltip(row == null || item == null || item.isEmpty() ? null
                        : new javafx.scene.control.Tooltip(item + "\n" + row.forkNote));
            }
        });

        Label noMatch = new Label("No repositories match the filter. Clear the filter box or the "
                + "\"Show …\" buttons to see everything.");
        Node welcome = welcomePanel(repoInput, tokenField);
        welcome.visibleProperty().bind(javafx.beans.binding.Bindings.isEmpty(rows));
        noMatch.visibleProperty().bind(welcome.visibleProperty().not());
        table.setPlaceholder(new StackPane(welcome, noMatch));

        table.setRowFactory(tv -> {
            TableRow<Row> row = new TableRow<>();
            row.setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !row.isEmpty()) {
                    openOnGitHub(row.getItem());
                }
            });
            return row;
        });
        MenuItem openItem = new MenuItem("Open on GitHub");
        openItem.setOnAction(e -> openOnGitHub(table.getSelectionModel().getSelectedItem()));
        MenuItem openFork = new MenuItem("Open active fork");
        openFork.setOnAction(e -> openFork(table.getSelectionModel().getSelectedItem()));
        MenuItem copyName = new MenuItem("Copy name");
        copyName.setOnAction(e -> copy(table.getSelectionModel().getSelectedItem(), false));
        MenuItem copyReport = new MenuItem("Copy report");
        copyReport.setOnAction(e -> copy(table.getSelectionModel().getSelectedItem(), true));
        table.setContextMenu(new ContextMenu(openItem, openFork, copyName, copyReport));
        table.getSelectionModel().selectedItemProperty().addListener((o, old, row) -> showDetail(row));

        // ---------- detail panel ----------
        detailTitle.getStyleClass().add("detail-title");
        detailLink.setOnAction(e -> openOnGitHub(table.getSelectionModel().getSelectedItem()));
        detailSource.getStyleClass().add("hint");
        detailFork.setOnAction(e -> openFork(table.getSelectionModel().getSelectedItem()));
        detailHistory.getStyleClass().add("hint");
        detailHistory.setWrapText(true);
        detailWarnings.getStyleClass().add("detail-warnings");
        detailWarnings.setWrapText(true);
        detailWarnings.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);   // wrap instead of cutting off with "..."
        HBox detailHeader = new HBox(10, detailTitle, detailStatus, detailVerdict, spacer(), detailLink);
        detailHeader.setAlignment(Pos.CENTER_LEFT);
        detailText.setEditable(false);
        detailText.setWrapText(true);
        detailText.getStyleClass().add("report");
        VBox.setVgrow(detailText, Priority.ALWAYS);
        VBox detail = new VBox(6, detailHeader, detailSource, detailWarnings, detailFork, detailHistory, detailText);
        detail.getStyleClass().add("detail");
        showDetail(null);

        SplitPane split = new SplitPane(table, detail);
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(0.56);
        VBox.setVgrow(split, Priority.ALWAYS);

        VBox main = new VBox(12, cards, toolbar, split);
        main.setPadding(new Insets(16));

        // ---------- status bar ----------
        progress = new ProgressBar(0);
        progress.setVisible(false);
        Button cancel = new Button("Cancel");
        cancel.getStyleClass().add("secondary");
        cancel.setVisible(false);
        cancel.setTooltip(tip("Stops the check. Results so far stay on screen but are not saved."));
        cancel.setOnAction(e -> {
            if (running != null) running.cancel();
        });
        HBox statusBar = new HBox(10, status, spacer(), progress, cancel);
        statusBar.setAlignment(Pos.CENTER_LEFT);
        statusBar.getStyleClass().add("status-bar");

        // ---------- run ----------
        run.setOnAction(e -> {
            if (running != null) return;
            if (npmLookupRunning) {   // the lookup still needs the status line and progress bar
                status.setText("Still looking up dependencies. Run the check when that finishes.");
                return;
            }
            Set<String> unique = new LinkedHashSet<>();   // keeps order, drops duplicates
            List<String> invalid = new ArrayList<>();
            for (String s : repoInput.getText().split("[,\\s]+")) {
                if (s.isBlank()) continue;
                try {
                    unique.add(GitHubClient.normalizeTarget(s));
                } catch (IllegalArgumentException ex) {
                    invalid.add(s);
                }
            }
            List<String> repos = List.copyOf(unique);
            String token = tokenField.getText().strip();
            if (!invalid.isEmpty()) {
                status.setText("Not a repository (use owner/name or owner/*): " + String.join(", ", invalid));
                repoInput.requestFocus();
                return;
            }
            if (repos.isEmpty()) {
                status.setText("Add at least one repository to the list first (step 1), or click \"Try an example\".");
                repoInput.requestFocus();
                return;
            }
            if (token.isEmpty()) {
                status.setText("Paste a GitHub token first (step 2). \"How do I get one?\" shows how, in about a minute.");
                tokenField.requestFocus();
                return;
            }
            try {
                months.commitValue();   // picks up a number typed into the spinner
            } catch (NumberFormatException ex) {
                months.cancelEdit();
                status.setText("Months must be a whole number from 1 to 120.");
                return;
            }
            String anthropicKey = anthropicField.getText().strip();
            if (rememberBox.isSelected()) {
                PREFS.put(TOKEN_KEY, token);
                if (anthropicKey.isEmpty()) PREFS.remove(ANTHROPIC_KEY);
                else PREFS.put(ANTHROPIC_KEY, anthropicKey);
            } else {   // unticking and running again forgets the saved keys
                PREFS.remove(TOKEN_KEY);
                PREFS.remove(ANTHROPIC_KEY);
            }
            PREFS.putBoolean(AI_KEY, aiBox.isSelected());
            PREFS.putBoolean(FIND_FORKS_KEY, findForksBox.isSelected());
            PREFS.put(REPOS_KEY, String.join("\n", repos));
            PREFS.putInt(MONTHS_KEY, months.getValue());

            Task<Checker.Report> task = checkTask(repos, new Checker(token, anthropicKey, months.getValue(),
                    aiBox.isSelected(), findForksBox.isSelected(),
                    forksBox.isSelected(), archivedBox.isSelected(), Checker.DEFAULT_MAX), months.getValue());
            running = task;
            status.textProperty().bind(task.messageProperty());
            progress.progressProperty().bind(task.progressProperty());
            rows.clear();
            showDetail(null);
            run.setDisable(true);
            progress.setVisible(true);
            cancel.setVisible(true);
            Runnable done = () -> {
                running = null;
                status.textProperty().unbind();
                progress.progressProperty().unbind();
                run.setDisable(false);
                progress.setVisible(false);
                cancel.setVisible(false);
            };
            int monthsUsed = months.getValue();
            task.setOnSucceeded(ev -> {
                done.run();
                finishRun(task.getValue(), monthsUsed, task.getMessage());
            });
            task.setOnCancelled(ev -> {
                done.run();
                status.setText("Cancelled after " + rows.size() + " repositories. Partial results are not saved.");
            });
            task.setOnFailed(ev -> {
                done.run();
                status.setText("Failed: " + task.getException().getMessage());
            });
            Thread t = new Thread(task, "repo-check");
            t.setDaemon(true);
            t.start();
        });

        BorderPane root = new BorderPane(main);
        ScrollPane sidebarScroll = new ScrollPane(sidebar);
        sidebarScroll.setFitToWidth(true);
        // Not fit-to-height: that would squeeze the repository list instead of scrolling on short windows.
        sidebarScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sidebarScroll.getStyleClass().add("sidebar-scroll");
        sidebarScroll.setMinWidth(270);
        root.setLeft(sidebarScroll);
        root.setBottom(statusBar);

        Scene scene = new Scene(root, 1180, 760);
        scene.getStylesheets().add(Theme.stylesheet());
        scene.getAccelerators().put(new javafx.scene.input.KeyCodeCombination(KeyCode.F1),
                () -> guide.show(stage, Guide.Topic.START));
        stage.setTitle("Repo Health Monitor");
        stage.setMinWidth(900);
        stage.setMinHeight(560);
        stage.setScene(scene);
        stage.show();
        restoreLastRun();
        if (repoInput.getText().isEmpty()) repoInput.requestFocus();
        else run.requestFocus();
    }

    // ---------- detail panel ----------

    private void showDetail(Row row) {
        boolean has = row != null;
        detailLink.setVisible(has);
        detailStatus.setVisible(has);
        detailVerdict.setVisible(has && !row.verdict.get().isEmpty());
        detailHistory.setVisible(has);
        detailHistory.setManaged(has);
        boolean fork = has && !row.fork.get().isEmpty();
        detailFork.setVisible(fork);
        detailFork.setManaged(fork);
        if (fork) detailFork.setText("Active fork: " + row.fork.get() + "  ·  " + row.forkNote + "  ↗");
        boolean warned = has && !row.warnings.get().isEmpty();
        detailWarnings.setVisible(warned);
        detailWarnings.setManaged(warned);
        if (warned) detailWarnings.setText("⚠ " + String.join("\n⚠ ", row.warningLines));
        if (!has) {
            detailTitle.setText(rows.isEmpty() ? "No results yet" : "Select a repository");
            detailSource.setText("Click a row in the table to see why it is stale or active, its history, "
                    + "Claude's assessment and any active fork.");
            detailText.clear();
            return;
        }
        detailTitle.setText(row.repo.get());
        styleBadge(detailStatus, row.status.get());
        styleBadge(detailVerdict, row.verdict.get());
        detailSource.setText((row.pkg.get().isEmpty() ? "" : npmEcosystem + ": " + row.pkg.get() + ".  ")
                + (row.failed ? "The check failed for this repository."
                : "Last upkeep " + row.lastActivity.get() + " (" + row.days.get() + " days ago, "
                  + row.source.get() + ")"
                  + (row.description.isBlank() ? "" : "  \u00b7  " + row.description)));
        detailHistory.setText(timelineText(row));
        detailText.setText(row.detail.get());
        detailText.positionCaret(0);
        detailText.setScrollTop(0);
    }

    /** e.g. "History: Stale Dec 6 · Active Nov 29 · Active Nov 22  (stale since Dec 6)" */
    private String timelineText(Row row) {
        List<History.Point> points = new ArrayList<>();
        points.add(new History.Point(row.checkedAt, row.entry()));
        for (History.Point p : History.timeline(row.key, runs)) {
            if (p.at().isBefore(row.checkedAt)) points.add(p);
        }
        if (points.size() == 1) return "History: first check of this repository.";
        StringBuilder sb = new StringBuilder("History: ");
        int shown = Math.min(8, points.size());
        for (int i = 0; i < shown; i++) {
            History.Entry e = points.get(i).entry();
            if (i > 0) sb.append("  \u00b7  ");
            sb.append(e.failed() ? "Error" : e.stale() ? "Stale" : "Active").append(' ')
              .append(SHORT_DATE.format(points.get(i).at().atZoneSameInstant(ZoneId.systemDefault())));
        }
        if (points.size() > shown) sb.append("  \u2026");
        if (row.stale) {
            int i = 0;
            while (i + 1 < points.size() && (points.get(i + 1).entry().stale() || points.get(i + 1).entry().failed())) i++;
            while (i > 0 && points.get(i).entry().failed()) i--;   // the streak starts at a stale result
            String since = SHORT_DATE.format(points.get(i).at().atZoneSameInstant(ZoneId.systemDefault()));
            sb.append(i + 1 == points.size() ? "   (stale since at least " : "   (stale since ").append(since).append(')');
        }
        return sb.toString();
    }

    private static final DateTimeFormatter SHORT_DATE = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH);

    // ---------- history ----------

    /** On startup, show the last saved run so the app opens with results. */
    private void restoreLastRun() {
        runs = new ArrayList<>(history.load());
        if (runs.isEmpty()) return;
        History.Run last = runs.get(0);
        List<History.Run> earlier = History.sameWindow(runs.subList(1, runs.size()), last.months());
        for (History.Entry e : last.entries()) {
            Row r = new Row(e, last.checkedAt());
            r.change.set(History.change(e, earlier).label);
            rows.add(r);
        }
        table.getSelectionModel().selectFirst();
        updateCounts();
        status.setText("Showing the last check, from " + describeTime(last.checkedAt())
                + ". Click \"Check repositories\" to refresh.");
    }

    /** After a full run: save it, so the next run can compare against it. */
    private void finishRun(Checker.Report report, int months, String message) {
        History.Run run = new History.Run(OffsetDateTime.now(ZoneOffset.UTC), months,
                rows.stream().map(Row::entry).toList());
        long changed = rows.stream().filter(Row::changed).count();
        try {
            history.save(run);
            runs.add(0, run);
            if (runs.size() > History.KEEP) runs = new ArrayList<>(runs.subList(0, History.KEEP));
        } catch (IOException ex) {
            message += " (Could not save history: " + ex.getMessage() + ")";
        }
        if (runs.size() > 1) message += " " + changed + " changed since the last check.";
        status.setText(message);
    }

    private void clearHistory() {
        if (running != null) {
            status.setText("A check is running. Wait for it to finish, or click Cancel, then clear the history.");
            return;
        }
        if (runs.isEmpty() && rows.isEmpty()) {
            status.setText("There is no history to clear.");
            return;
        }
        String what = runs.size() == 1 ? "the 1 saved check" : "the " + runs.size() + " saved checks";
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        Label body = new Label("This deletes " + what + " from this computer and clears the results on screen. "
                + "The Change column starts over with your next check.\n\n"
                + "Your repository list, GitHub token, Anthropic key and settings are kept.\n\n"
                + "This cannot be undone.");
        body.setWrapText(true);
        Label where = hint("Saved in " + history.dir());
        VBox content = new VBox(10, body, where);
        content.setPrefWidth(440);
        confirm.getDialogPane().setContent(content);
        confirm.getDialogPane().setMinHeight(Region.USE_PREF_SIZE);
        confirm.initOwner(stage);
        confirm.setTitle("Clear history");
        confirm.setHeaderText("Delete all saved checks?");
        confirm.getDialogPane().getStylesheets().add(Theme.stylesheet());
        ((Button) confirm.getDialogPane().lookupButton(javafx.scene.control.ButtonType.OK)).setText("Delete history");
        confirm.showAndWait().filter(b -> b == javafx.scene.control.ButtonType.OK).ifPresent(b -> {
            try {
                history.clear();
            } catch (IOException ex) {
                error("Could not clear history", ex.getMessage());
                return;
            }
            runs = new ArrayList<>();
            rows.clear();   // the welcome checklist shows again, like a first start
            updateCounts();
            showDetail(null);
            status.setText("History cleared. Click \"Check repositories\" to start a new one.");
        });
    }

    private static String describeTime(OffsetDateTime t) {
        long days = ChronoUnit.DAYS.between(t.toLocalDate(), OffsetDateTime.now(t.getOffset()).toLocalDate());
        String when = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.ENGLISH)
                .format(t.atZoneSameInstant(ZoneId.systemDefault()));
        return when + (days == 0 ? " (today)" : days == 1 ? " (yesterday)" : " (" + days + " days ago)");
    }

    private void updateCounts() {
        long stale = rows.stream().filter(Row::stale).count();
        long errors = rows.stream().filter(Row::error).count();
        checkedValue.setText(Integer.toString(rows.size()));
        staleValue.setText(Long.toString(stale));
        errorValue.setText(Long.toString(errors));
        activeValue.setText(Long.toString(rows.size() - stale - errors));
        changedValue.setText(Long.toString(rows.stream().filter(Row::changed).count()));
    }

    // ---------- actions ----------

    private void openFork(Row row) {
        if (row != null && !row.fork.get().isEmpty()) getHostServices().showDocument("https://github.com/" + row.fork.get());
    }

    private void openOnGitHub(Row row) {
        if (row != null) getHostServices().showDocument("https://github.com/" + row.repo.get());
    }

    private static void copy(Row row, boolean report) {
        if (row == null) return;
        ClipboardContent content = new ClipboardContent();
        content.putString(report ? row.detail.get() : row.repo.get());
        Clipboard.getSystemClipboard().setContent(content);
    }

    private void loadReposFromFile(TextArea repoInput) {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Load repositories");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Text files", "*.txt", "*.csv"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        File file = chooser.showOpenDialog(stage);
        if (file == null) return;
        try {
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8).stream()
                    .map(String::strip)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .toList();
            String existing = repoInput.getText().strip();
            repoInput.setText((existing.isEmpty() ? "" : existing + "\n") + String.join("\n", lines));
        } catch (IOException ex) {
            error("Could not read " + file.getName(), ex.getMessage());
        }
    }

    /** Reads a build file, finds each dependency's GitHub repo (off the UI thread) and adds them to the list. */
    private void loadNpmPackages(TextArea repoInput) {
        // Changing the package labels mid-check would mix two mappings in one table.
        if (running != null) {
            status.setText("A check is running. Wait for it to finish, or click Cancel, then load the dependencies.");
            return;
        }
        if (npmLookupRunning) {
            status.setText("Still looking up the last dependency file…");
            return;
        }
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Load dependencies");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Build files", "package.json", "*requirements*.txt", "pyproject.toml", "Pipfile",
                        "pom.xml", "build.gradle", "build.gradle.kts", "libs.versions.toml", "go.mod", "Cargo.toml", "Gemfile", "composer.json",
                        "*.csproj", "*.fsproj", "*.vbproj", "packages.config", "pubspec.yaml"),
                new FileChooser.ExtensionFilter("All files", "*.*"));
        File file = chooser.showOpenDialog(stage);
        if (file == null) return;
        Dependencies.Parsed parsed;
        try {
            parsed = Dependencies.read(file.toPath());
        } catch (IOException | IllegalArgumentException ex) {
            error("Could not read " + file.getName(), ex.getMessage());
            return;
        }
        List<Dependencies.Dependency> deps = parsed.deps();
        if (deps.isEmpty() && parsed.unread().isEmpty()) {
            status.setText("No dependencies found in " + file.getName() + ".");
            return;
        }
        String eco = parsed.ecosystem();
        int total = deps.size();
        String noun = Dependencies.noun(eco, total);
        status.setText("Looking up " + total + " " + eco + " " + noun + "…");
        progress.setProgress(0);
        progress.setVisible(total > 0);
        npmLookupRunning = true;
        Thread lookup = new Thread(() -> {
            try {
                Dependencies.Mapping m = Dependencies.lookUp(parsed, done -> Platform.runLater(() -> {
                    if ((double) done / total < progress.getProgress()) return;   // updates can arrive out of order
                    progress.setProgress((double) done / total);
                    status.setText("Looking up " + done + " of " + total + " " + eco + " " + noun + "…");
                }));
                Platform.runLater(() -> {
                    npmLookupRunning = false;
                    progress.setVisible(false);
                    showNpmMapping(m, eco, repoInput);
                });
            } catch (InterruptedException ex) {
                Platform.runLater(() -> {
                    npmLookupRunning = false;
                    progress.setVisible(false);
                    status.setText("Dependency lookup interrupted.");
                });
            }
        }, "npm-lookup");
        lookup.setDaemon(true);
        lookup.start();
    }

    /** Adds the mapped repos to the list and says which packages could not be mapped. */
    private void showNpmMapping(Dependencies.Mapping m, String eco, TextArea repoInput) {
        npm = m;
        npmEcosystem = eco;
        if (!m.repos().isEmpty()) {
            String existing = repoInput.getText().strip();
            repoInput.setText((existing.isEmpty() ? "" : existing + "\n") + String.join("\n", m.repos().keySet()));
        }
        int mapped = m.packageCount() - m.unmapped().size();
        String summary = mapped + " of " + m.packageCount() + " " + Dependencies.noun(eco, m.packageCount()) + " map to "
                + m.repos().size() + " GitHub repos.";
        boolean lockNote = m.lock() != null && m.lock().note() != null;
        if (m.unmapped().isEmpty() && !lockNote && m.transitive().isEmpty()) {
            status.setText(m.packageCount() + " " + Dependencies.noun(eco, m.packageCount()) + " map to "
                    + m.repos().size() + " GitHub repos.");
            return;
        }
        status.setText(summary);
        StringBuilder sb = new StringBuilder();
        for (Dependencies.Unmapped u : m.unmapped()) {
            sb.append(u.dependency().name()).append(u.dependency().dev() ? " (dev)" : "")
                    .append("  —  ").append(u.reason());
            if (!m.warnings(u.dependency()).isEmpty()) sb.append("  (").append(String.join("; ", m.warnings(u.dependency()))).append(')');
            sb.append('\n');
        }
        if (lockNote) sb.append('\n').append(m.lock().note()).append('\n');
        if (m.vulnerabilityNote() != null) sb.append('\n').append(m.vulnerabilityNote()).append('\n');
        if (!m.transitive().isEmpty()) {
            sb.append('\n').append(Main.TRANSITIVE_TITLE).append(":\n");
            for (String line : Main.transitiveLines(m)) sb.append(line).append('\n');
        }
        Alert alert = new Alert(Alert.AlertType.INFORMATION, sb.toString().strip());
        alert.initOwner(stage);
        alert.setTitle(eco + " " + Dependencies.noun(eco, 2));
        alert.setHeaderText(m.unmapped().isEmpty() ? summary : summary.substring(0, summary.length() - 1) + ". Not mapped:");
        alert.getDialogPane().getStylesheets().add(Theme.stylesheet());
        alert.showAndWait();
    }

    private void exportCsv() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export results");
        chooser.setInitialFileName("repo-health.csv");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("CSV", "*.csv"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) return;
        StringBuilder sb = new StringBuilder("repository,dependency,status,change,last_upkeep,days_ago,from,ai_verdict,active_fork\r\n");
        for (Row r : table.getItems()) {   // what is shown, in the shown order
            sb.append(String.join(",", csv(r.repo.get()), csv(r.pkg.get()), csv(r.status.get()), csv(r.change.get()),
                    csv(r.lastActivity.get()),
                    csv(r.days.get()), csv(r.source.get()), csv(r.verdict.get()),
                    csv(r.fork.get()))).append("\r\n");
        }
        try {
            Files.writeString(file.toPath(), sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            error("Could not save " + file.getName(), ex.getMessage());
        }
    }

    private static String csv(String value) {
        String v = value == null ? "" : value;
        return v.matches(".*[\",\\r\\n].*") ? "\"" + v.replace("\"", "\"\"") + "\"" : v;
    }

    private void error(String header, String message) {
        Alert alert = new Alert(Alert.AlertType.ERROR, message);
        alert.initOwner(stage);
        alert.setHeaderText(header);
        alert.showAndWait();
    }

    /** A short step-by-step guide for people who have never made a GitHub token. */
    private void showTokenHelp() {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(stage);
        alert.setTitle("How to get a GitHub token");
        alert.setHeaderText("Create a fine-grained token (about one minute)");

        Label steps = new Label("""
                1. Sign in to GitHub, then open the link below.
                2. Token name: anything, e.g. repo-health-monitor.
                   Expiration: pick a short one, such as 30 or 90 days.
                3. Repository access: choose "Public repositories (read-only)" to check public repos.
                   For private repos, choose "Only select repositories" and pick them.
                4. No extra permissions are needed: read access to repositories is enough.
                5. Click "Generate token" and copy it right away. GitHub shows it only once.
                6. Paste it into the token field in this app. Tick "Remember keys on this
                   computer" if you want it kept.

                Treat the token like a password: never share it or commit it to git.
                """);
        steps.setWrapText(true);

        Hyperlink link = new Hyperlink(TOKEN_URL);
        link.setOnAction(e -> getHostServices().showDocument(TOKEN_URL));

        VBox box = new VBox(10, steps, link);
        box.setPrefWidth(520);
        alert.getDialogPane().setContent(box);
        alert.getDialogPane().getStylesheets().add(Theme.stylesheet());
        alert.showAndWait();
    }

    // ---------- background work ----------

    /** Runs the Checker on a background thread and pushes each result to the table via runLater. */
    private Task<Checker.Report> checkTask(List<String> targets, Checker checker, int months) {
        // compare against what was saved before this run, with the same window
        List<History.Run> earlier = History.sameWindow(runs, months);
        OffsetDateTime startedAt = OffsetDateTime.now(ZoneOffset.UTC);
        return new Task<>() {
            @Override
            protected Checker.Report call() throws InterruptedException {
                Map<String, Row> byRepo = new ConcurrentHashMap<>();
                Checker.Report report = checker.run(targets, new Checker.Listener() {
                    @Override
                    public void message(String text) {
                        updateMessage(text);
                    }

                    @Override
                    public void started(int total) {
                        updateMessage("Checking " + total + " repositories\u2026");
                        updateProgress(0, Math.max(1, total));
                    }

                    @Override
                    public void checked(Checker.Result result, int done, int total) {
                        addRow(result, byRepo, earlier, startedAt);
                        updateMessage("Checked " + done + " of " + total + "\u2026");
                        updateProgress(done, total);
                    }

                    @Override
                    public void askingModel(String repo) {
                        Row r = byRepo.get(repo);
                        if (r != null) Platform.runLater(() -> r.verdict.set("asking\u2026"));
                    }

                    @Override
                    public void assessed(Checker.Result result) {
                        Row r = byRepo.get(result.repo());
                        if (r == null) return;
                        History.Entry e = History.entryOf(result);
                        Platform.runLater(() -> r.update(e));
                    }
                });
                // Listing errors (e.g. an unknown owner) come back without a "checked" call.
                for (Checker.Result r : report.results()) {
                    if (!byRepo.containsKey(r.repo())) addRow(r, byRepo, earlier, startedAt);
                }
                long stale = report.stale();
                long errors = report.errors();
                updateMessage("Done: " + stale + " of " + (report.results().size() - errors)
                        + " stale (no upkeep by a person in " + months + "+ months)"
                        + (errors > 0 ? ", " + errors + " could not be checked" : "")
                        + (report.notChecked() > 0 ? ", " + report.notChecked() + " more not checked (limit "
                           + Checker.DEFAULT_MAX + " per run)" : "") + "."
                        + (report.claudeProblem() == null ? "" : " Claude was skipped: " + report.claudeProblem() + "."));
                updateProgress(1, 1);
                return report;
            }
        };
    }

    private void addRow(Checker.Result result, Map<String, Row> byRepo, List<History.Run> earlier,
                        OffsetDateTime checkedAt) {
        Row r = new Row(result, checkedAt);
        if (npm != null) {
            r.pkg.set(npm.label(result.repo()));
            r.warnings.set(npm.warningsFor(result.repo()));
            r.warningLines = npm.warningLines(result.repo());
        }
        r.change.set(History.change(History.entryOf(result), earlier).label);
        byRepo.put(result.repo(), r);
        Platform.runLater(() -> {
            Runnable refresh = () -> {
                if (table.getSelectionModel().getSelectedItem() == r) showDetail(r);
            };
            r.detail.addListener((obs, old, text) -> refresh.run());
            r.verdict.addListener((obs, old, text) -> refresh.run());
            rows.add(r);
            if (rows.size() == 1) table.getSelectionModel().selectFirst();
        });
    }

    // ---------- small UI helpers ----------

    private static TableCell<Row, String> badgeCell() {
        return new TableCell<>() {
            private final Label badge = new Label();

            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                setText(null);
                if (empty || item == null || item.isEmpty()) {
                    setGraphic(null);
                } else {
                    styleBadge(badge, item);
                    setGraphic(badge);
                }
            }
        };
    }

    /** Sets a label's text and colors it by meaning: green good, red bad, amber caution. */
    private static void styleBadge(Label label, String text) {
        label.setText(text);
        label.getStyleClass().removeIf(c -> c.startsWith("badge"));
        String kind = switch (text.toUpperCase(Locale.ROOT)) {
            case "ACTIVE", "RECOVERED" -> "badge-active";
            case "STALE", "ABANDONED", "NEWLY STALE" -> "badge-stale";
            case "ERROR", "SLOW-MOVING", "NEW ERROR" -> "badge-warn";
            case "FINISHED", "NEW" -> "badge-info";
            default -> "badge-neutral";
        };
        label.getStyleClass().addAll("badge", kind);
    }

    private static VBox card(Label value, String caption, String styleClass, String explanation) {
        VBox card = card(value, caption, styleClass);
        Tooltip.install(card, tip(explanation));
        return card;
    }

    private static VBox card(Label value, String caption, String styleClass) {
        value.getStyleClass().add("card-value");
        Label label = new Label(caption);
        label.getStyleClass().add("card-label");
        VBox card = new VBox(0, value, label);
        card.getStyleClass().add("card");
        if (styleClass != null) card.getStyleClass().add(styleClass);
        card.setMinWidth(120);
        HBox.setHgrow(card, Priority.ALWAYS);
        card.setMaxWidth(Double.MAX_VALUE);
        return card;
    }

    /** A tooltip that wraps and appears quickly, for explaining what a control does. */
    private static Tooltip tip(String text) {
        Tooltip t = new Tooltip(text);
        t.setWrapText(true);
        t.setMaxWidth(340);
        t.setShowDelay(javafx.util.Duration.millis(350));
        t.setShowDuration(javafx.util.Duration.seconds(30));
        return t;
    }

    /** "1  REPOSITORIES TO CHECK": a numbered step heading in the sidebar ("+" for optional ones). */
    private static HBox stepHeader(String number, String text, boolean optional) {
        Label n = new Label(number);
        n.getStyleClass().add("step-number");
        if (optional) n.getStyleClass().add("step-number-optional");
        HBox box = new HBox(6, n, section(text));
        box.setAlignment(Pos.BOTTOM_LEFT);
        return box;
    }

    /** Puts a column's title in a label with a tooltip, so hovering the header explains the column. */
    private static void explain(TableColumn<Row, String> column, String explanation) {
        Label header = new Label(column.getText());
        header.setTooltip(tip(explanation));
        column.setText("");
        column.setGraphic(header);
    }

    /**
     * Shown instead of the empty table until the first results exist: the three setup steps, each ticked
     * off as it is done, an example list to try, and the way to the guide.
     */
    private Node welcomePanel(TextArea repoInput, PasswordField tokenField) {
        Label heading = new Label("Welcome! Let's check your first repositories.");
        heading.getStyleClass().add("welcome-title");
        Label intro = new Label("This app finds GitHub repositories that nobody looks after anymore: no commit, "
                + "release, merged pull request or maintainer reply by a person for months.");
        intro.setWrapText(true);
        intro.setMinHeight(Region.USE_PREF_SIZE);
        intro.setPrefWidth(520);
        intro.getStyleClass().add("welcome-text");

        Label step1 = new Label();
        Label step2 = new Label();
        Label step3 = new Label("Click \"Check repositories\" (step 4 on the left).");
        step3.getStyleClass().add("welcome-step");
        Runnable refresh = () -> {
            tick(step1, !repoInput.getText().isBlank(), "Add repositories to the list on the left (step 1).");
            tick(step2, !tokenField.getText().isBlank(), "Paste a GitHub token (step 2).");
        };
        repoInput.textProperty().addListener((o, a, b) -> refresh.run());
        tokenField.textProperty().addListener((o, a, b) -> refresh.run());
        refresh.run();

        Button example = new Button("Try an example");
        example.getStyleClass().add("secondary");
        example.setTooltip(tip("Fills the list with five well-known repositories, some active and some stale."));
        example.setOnAction(e -> {
            String now = repoInput.getText().strip();
            repoInput.setText(now.isEmpty() ? EXAMPLE_REPOS : now + "\n" + EXAMPLE_REPOS);
        });
        Button tokenSteps = new Button("How do I get a token?");
        tokenSteps.getStyleClass().add("secondary");
        tokenSteps.setOnAction(e -> showTokenHelp());
        Button openGuide = new Button("Open the guide");
        openGuide.getStyleClass().add("secondary");
        openGuide.setOnAction(e -> guide.show(stage, Guide.Topic.START));
        HBox buttons = new HBox(8, example, tokenSteps, openGuide);

        Label optional = new Label("Optional: tick \"Ask Claude to judge stale repos\" for a verdict on each stale "
                + "repo (needs an Anthropic account). Hover over anything for a short explanation.");
        optional.setWrapText(true);
        optional.setMinHeight(Region.USE_PREF_SIZE);
        optional.setPrefWidth(520);
        optional.getStyleClass().add("hint");

        VBox box = new VBox(10, heading, intro, step1, step2, step3, buttons, optional);
        box.getStyleClass().add("welcome");
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMaxWidth(560);
        box.setMaxHeight(Region.USE_PREF_SIZE);
        return box;
    }

    private static void tick(Label label, boolean done, String text) {
        label.setText((done ? "✓  " : "○  ") + text);
        label.getStyleClass().setAll("label", "welcome-step", done ? "welcome-done" : "welcome-todo");
    }

    private static Label section(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("section-label");
        return l;
    }

    private static Label hint(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("hint");
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        return l;
    }

    private static Hyperlink smallLink(String text) {
        Hyperlink h = new Hyperlink(text);
        h.getStyleClass().add("hint-link");
        return h;
    }

    private static Node spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static Node gap(double height) {
        Region r = new Region();
        r.setMinHeight(height);
        return r;
    }

    private static TableColumn<Row, String> col(String title, double width, Function<Row, SimpleStringProperty> prop) {
        TableColumn<Row, String> c = new TableColumn<>(title);
        c.setPrefWidth(width);
        c.setCellValueFactory(cd -> prop.apply(cd.getValue()));
        return c;
    }

    private static long daysValue(String days) {
        try {
            return Long.parseLong(days);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;   // error rows have no day count; sort them last
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
