package repomonitor;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * The app's stylesheet. It lives in code and is loaded as a data: URI (JavaFX 17+), so plain
 * javac builds need no resource-copying step.
 */
final class Theme {

    private Theme() {}

    static String stylesheet() {
        return "data:text/css;base64," + Base64.getEncoder().encodeToString(CSS.getBytes(StandardCharsets.UTF_8));
    }

    private static final String CSS = """
            .root {
                -fx-font-family: "Segoe UI", "SF Pro Text", "Helvetica Neue", sans-serif;
                -fx-font-size: 13px;
                -fx-background-color: #f4f5f7;
                -fx-accent: #2563eb;
                -fx-focus-color: #2563eb;
                -fx-faint-focus-color: #2563eb22;
                -text-muted: #6b7280;
                -line: #e3e6ea;
            }

            /* ---------- sidebar ---------- */
            .sidebar {
                -fx-background-color: white;
                -fx-border-color: transparent -line transparent transparent;
                -fx-padding: 20 18 18 18;
                -fx-spacing: 6;
            }
            .app-title { -fx-font-size: 18px; -fx-font-weight: bold; -fx-text-fill: #111827; }
            .app-subtitle { -fx-text-fill: -text-muted; -fx-padding: 0 0 6 0; }
            .section-label {
                -fx-font-size: 11px; -fx-font-weight: bold; -fx-text-fill: -text-muted;
                -fx-padding: 12 0 2 0;
            }
            .hint { -fx-text-fill: -text-muted; -fx-font-size: 11.5px; }
            .hint-link { -fx-font-size: 11.5px; -fx-padding: 0; -fx-border-width: 0; }
            .text-input { -fx-background-radius: 6; }

            .primary {
                -fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-weight: bold;
                -fx-background-radius: 6; -fx-padding: 9 14; -fx-cursor: hand;
            }
            .primary:hover { -fx-background-color: #1d4ed8; }
            .primary:pressed { -fx-background-color: #1e40af; }
            .secondary {
                -fx-background-color: white; -fx-border-color: #d1d5db; -fx-border-radius: 6;
                -fx-background-radius: 6; -fx-padding: 6 12; -fx-cursor: hand; -fx-text-fill: #1f2937;
            }
            .secondary:hover { -fx-background-color: #f3f4f6; }

            /* ---------- summary cards ---------- */
            .card {
                -fx-background-color: white; -fx-background-radius: 8;
                -fx-border-color: -line; -fx-border-radius: 8; -fx-padding: 10 16;
            }
            .card-value { -fx-font-size: 24px; -fx-font-weight: bold; -fx-text-fill: #111827; }
            .card-label { -fx-text-fill: -text-muted; -fx-font-size: 11.5px; }
            .card-active .card-value { -fx-text-fill: #15803d; }
            .card-stale .card-value { -fx-text-fill: #b91c1c; }
            .card-error .card-value { -fx-text-fill: #b45309; }
            .card-changed .card-value { -fx-text-fill: #1d4ed8; }

            /* ---------- toolbar ---------- */
            .toggle-button {
                -fx-background-color: white; -fx-border-color: #d1d5db; -fx-border-radius: 6;
                -fx-background-radius: 6; -fx-padding: 6 12; -fx-cursor: hand;
            }
            .toggle-button:selected {
                -fx-background-color: #fee2e2; -fx-border-color: #fca5a5; -fx-text-fill: #991b1b;
            }

            /* ---------- badges ---------- */
            .badge {
                -fx-background-radius: 999; -fx-padding: 2 9; -fx-font-size: 11.5px; -fx-font-weight: bold;
            }
            .badge-active   { -fx-background-color: #dcfce7; -fx-text-fill: #166534; }
            .badge-stale    { -fx-background-color: #fee2e2; -fx-text-fill: #991b1b; }
            .badge-warn     { -fx-background-color: #fef3c7; -fx-text-fill: #92400e; }
            .badge-info     { -fx-background-color: #dbeafe; -fx-text-fill: #1e40af; }
            .badge-neutral  { -fx-background-color: #eef0f3; -fx-text-fill: #374151; }

            /* ---------- table ---------- */
            .table-view {
                -fx-background-color: white; -fx-background-radius: 8;
                -fx-border-color: -line; -fx-border-radius: 8; -fx-padding: 1;
                -fx-table-cell-border-color: transparent;
                -fx-selection-bar: #dbe7fe;               /* light blue; Modena then picks dark text */
                -fx-selection-bar-non-focused: #e8eefb;
                -fx-control-inner-background-alt: #fbfcfd;
                -fx-cell-focus-inner-border: transparent;
            }
            .table-view .column-header-background {
                -fx-background-color: #f9fafb; -fx-background-radius: 8 8 0 0;
            }
            .table-view .column-header, .table-view .filler {
                -fx-background-color: transparent;
                -fx-border-color: transparent transparent -line transparent;
                -fx-size: 34px;
            }
            .table-view .column-header .label {
                -fx-text-fill: #4b5563; -fx-font-weight: bold; -fx-font-size: 12px;
                -fx-alignment: center-left; -fx-padding: 0 8;
            }
            .table-row-cell { -fx-cell-size: 34px; -fx-border-color: transparent transparent #f0f1f3 transparent; }
            .table-row-cell .table-cell { -fx-padding: 0 8; -fx-alignment: center-left; }
            .table-row-cell .numeric { -fx-alignment: center-right; }
            .table-view .placeholder .label { -fx-text-fill: -text-muted; }

            /* ---------- detail panel ---------- */
            .detail {
                -fx-background-color: white; -fx-background-radius: 8;
                -fx-border-color: -line; -fx-border-radius: 8; -fx-padding: 12 14;
            }
            .detail-warnings { -fx-text-fill: #92400e; }
            .detail-title { -fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #111827; }
            .report {
                -fx-font-family: "Cascadia Mono", "Consolas", "Menlo", monospace; -fx-font-size: 12px;
                -fx-background-color: transparent; -fx-background-insets: 0; -fx-padding: 0;
            }
            .report .content { -fx-background-color: #fafbfc; -fx-background-radius: 6; -fx-padding: 8; }
            .report:focused { -fx-background-color: transparent; }

            .split-pane { -fx-background-color: transparent; -fx-padding: 0; }
            .split-pane > .split-pane-divider { -fx-background-color: transparent; -fx-padding: 4 0; }

            /* ---------- status bar ---------- */
            .status-bar {
                -fx-background-color: white; -fx-border-color: -line transparent transparent transparent;
                -fx-padding: 6 14;
            }
            .status-text { -fx-text-fill: #374151; }
            .progress-bar { -fx-pref-width: 160px; }
            .progress-bar > .bar { -fx-background-radius: 3; -fx-padding: 3; }
            .progress-bar > .track { -fx-background-radius: 3; }

            /* ---------- sidebar steps and help ---------- */
            .step-number {
                -fx-background-color: #2563eb; -fx-text-fill: white; -fx-font-size: 10.5px; -fx-font-weight: bold;
                -fx-background-radius: 9; -fx-min-width: 18; -fx-min-height: 18; -fx-alignment: center;
            }
            .step-number-optional { -fx-background-color: #9ca3af; }
            .guide-button { -fx-font-size: 11.5px; -fx-padding: 3 10; }
            .sidebar-scroll, .sidebar-scroll > .viewport { -fx-background-color: white; -fx-background-insets: 0; }
            .sidebar-scroll { -fx-padding: 0; -fx-border-color: transparent -line transparent transparent; }

            /* ---------- welcome panel (empty table) ---------- */
            .welcome { -fx-padding: 24 32; -fx-max-width: 560; }
            .welcome-title { -fx-font-size: 17px; -fx-font-weight: bold; -fx-text-fill: #111827; }
            .welcome-text { -fx-text-fill: #374151; }
            .welcome-step { -fx-font-size: 13px; -fx-text-fill: #111827; }
            .welcome-done { -fx-text-fill: #15803d; }
            .welcome-todo { -fx-text-fill: #9ca3af; }

            /* ---------- guide window ---------- */
            .guide-scroll, .guide-scroll > .viewport { -fx-background-color: white; }
            .guide-title { -fx-font-size: 15px; -fx-font-weight: bold; -fx-text-fill: #111827; -fx-padding: 8 0 0 0; }
            .guide-text { -fx-text-fill: #374151; -fx-line-spacing: 2; }
            .guide-term { -fx-font-weight: bold; -fx-text-fill: #111827; }
            .guide-step-title { -fx-font-weight: bold; -fx-text-fill: #111827; }
            .guide-step-number {
                -fx-background-color: #dbeafe; -fx-text-fill: #1e40af; -fx-font-weight: bold;
                -fx-background-radius: 14; -fx-min-width: 28; -fx-min-height: 28; -fx-alignment: center;
            }
            """;
}
