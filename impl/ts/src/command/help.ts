// The command's `--help` texts, for the command and for each subcommand.

import { BROWSERS } from "../host/guard.ts";
import { APPLY_MODES, DEPTHS, MISMATCH_POLICIES } from "../protocol/index.ts";
import { HOME_LAYOUT } from "./layout.ts";

export const PROGRAM = "declarative-tab-groups";

type OptionEntry = readonly [flag: string, lines: readonly string[]];

const formatOptions = (
  entries: readonly OptionEntry[],
  columnWidth: number,
): string => {
  const indent = " ".repeat(columnWidth);
  return [
    "Options:",
    ...entries.map(([flag, [first, ...rest]]) =>
      [
        `  ${flag.padEnd(columnWidth - 2)}${first}`,
        ...rest.map((line) => `${indent}${line}`),
      ].join("\n"),
    ),
  ].join("\n");
};

const exitStatuses = (...lines: readonly string[]): string =>
  ["Exit statuses:", ...lines].join("\n");

const EXIT_SUCCESS = "  0  success";

const EXIT_REQUEST_FAILED =
  "  1  the request failed (including precondition-failed); error details are on standard error";

const EXIT_SETUP_FAILED = `  1  install refused a path that holds something else, changing nothing;
     a step could not be carried out; or the system is not macOS`;

const EXIT_REQUEST_USAGE =
  "  2  usage error: a bad option, argument, JSON payload, or unusable socket path";

const EXIT_SETUP_USAGE = `  2  usage error: a bad option or argument, or a HOME that is not an
     absolute path`;

const EXIT_KEPT_UNSUBMITTED =
  "  3  apply succeeded, but skipped tabs that hold an unsubmitted form";

const EXIT_NOT_CONNECTED = `  4  not connected: no host listens on the socket, none answers within 130
     seconds, or the host has no connection to the extension, as when
     Chrome or Brave is not running`;

const EXIT_STATUSES = exitStatuses(
  EXIT_SUCCESS,
  EXIT_REQUEST_FAILED,
  EXIT_REQUEST_USAGE,
  EXIT_KEPT_UNSUBMITTED,
  EXIT_NOT_CONNECTED,
);

const SETUP_EXIT_STATUSES = exitStatuses(
  EXIT_SUCCESS,
  EXIT_SETUP_FAILED,
  EXIT_SETUP_USAGE,
);

const ALL_EXIT_STATUSES = exitStatuses(
  EXIT_SUCCESS,
  `  1  failure: the request failed (including precondition-failed), with
     error.code and error.message on standard error; or install refused
     a path that holds something else, changing nothing; or a step of
     install or uninstall could not be carried out; or not macOS`,
  `  2  usage error: a bad option, argument or JSON payload, an unusable
     socket path, or a HOME that is not an absolute path`,
  EXIT_KEPT_UNSUBMITTED,
  EXIT_NOT_CONNECTED,
);

const TARGET_HOST_OPTIONS: readonly OptionEntry[] = [
  [
    "--browser <name>",
    [
      `narrow to one browser: ${BROWSERS.join(", ")} (only needed when ambiguous)`,
    ],
  ],
  [
    "--pid <pid>",
    ["narrow to one host process ID (only needed when ambiguous)"],
  ],
  ["--socket <path>", ["connect directly to this Unix socket path"]],
];

const PROVENANCE_OPTIONS: readonly OptionEntry[] = [
  [
    "--caller <name>",
    ["short caller label recorded in command console history"],
  ],
  ["--reason <text>", ["human reason recorded in command console history"]],
];

const JSON_OPTION: OptionEntry = [
  "--json",
  [
    "print the response exactly as the host sent it; when",
    "no host answers, the not-connected failure the",
    "command makes in its place",
  ],
];

const HELP_OPTION: OptionEntry = ["-h, --help", ["print this help"]];

const SETUP_OPTIONS_AND_EXITS = `${formatOptions(
  [["--dry-run", ["print each step and change nothing"]], HELP_OPTION],
  15,
)}

${SETUP_EXIT_STATUSES}`;

export const MAIN_HELP = `${PROGRAM}: query and declaratively reconcile Google Chrome and Brave windows, tab groups, and tabs

Usage:
  ${PROGRAM} <command> [<option>...]
  ${PROGRAM} --help | --version

Commands:
  query         query windows, tab groups, and tabs with projection and JsonLogic filtering
  apply         reconcile declarative window, group, and tab changes without taking focus
  status        print the versions of the command, the extension and the browser
  install       link the native host and the extension for this user
  uninstall     remove those links
  which         find a Chromium-family window by URL marker, list windows, or resolve an app
  wake          give a Chromium-family browser a window without taking focus
  focus         bring the first Chromium-family tab matching a URL prefix to the front
  review-queue  reconcile a review queue into a tab group without taking focus

${formatOptions(
  [
    [
      "-h, --help",
      [
        `print this help; "${PROGRAM} <command> --help" prints a`,
        "command's own help",
      ],
    ],
    ["--version", ["print the command's version"]],
  ],
  15,
)}

The commands query, apply and status discover live native-messaging hosts
under \${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/
(or use --socket / $DECLARATIVE_TAB_GROUPS_SOCKET directly). When one host
matches, it is used automatically; when several match, the command fails
and lists the flags needed to disambiguate (--browser, --pid, or --socket).
Every request speaks protocol 2 and waits at most 130 seconds without
starting any browser or retrying.

${ALL_EXIT_STATUSES}

Example:
  ${PROGRAM} query --depth tabs --json
`;

export const QUERY_HELP = `${PROGRAM} query: inspect windows, tab groups, and tabs

Usage:
  ${PROGRAM} query [<option>...]

Returns the browser's { Window -> Group | Tab } tree in deterministic order
with optional depth truncation, per-node field projection, and JsonLogic
where predicates.

${formatOptions(
  [
    ...TARGET_HOST_OPTIONS,
    ["--depth <depth>", [`tree depth: ${DEPTHS.join(", ")} (default: tabs)`]],
    [
      "--include-window-fields <csv>",
      ["comma-separated window fields to include"],
    ],
    [
      "--exclude-window-fields <csv>",
      ["comma-separated window fields to exclude"],
    ],
    [
      "--include-group-fields <csv>",
      ["comma-separated group fields to include"],
    ],
    [
      "--exclude-group-fields <csv>",
      ["comma-separated group fields to exclude"],
    ],
    [
      "--include-tab-fields <csv>",
      [
        "comma-separated tab fields to include (include 'form' for form checks)",
      ],
    ],
    ["--exclude-tab-fields <csv>", ["comma-separated tab fields to exclude"]],
    [
      "--where <json>",
      ["inline JSON object { window?, group?, tab? } of JsonLogic rules"],
    ],
    [
      "--where-from <file>",
      ["read the where JSON object from <file>, or - for standard input"],
    ],
    [
      "--no-prune-empty",
      ["keep empty windows/groups when where filters deeper nodes"],
    ],
    ...PROVENANCE_OPTIONS,
    JSON_OPTION,
    HELP_OPTION,
  ],
  33,
)}

${EXIT_STATUSES}

Example:
  ${PROGRAM} query --depth groups --json
`;

export const APPLY_HELP = `${PROGRAM} apply: reconcile declarative browser changes without taking focus

Usage:
  ${PROGRAM} apply --from <file> [<option>...]

Reads an apply payload JSON object (either a full protocol 2 apply request
or a shorthand object holding changes / require / mode / onMismatch /
dryRun / waitForLoad / meta) from <file>, or standard input when <file> is -.
CLI flags override matching top-level fields.

${formatOptions(
  [
    ...TARGET_HOST_OPTIONS,
    [
      "--from <file>",
      ["read the apply JSON payload from <file>, or - for stdin (required)"],
    ],
    [
      "--mode <mode>",
      [`default change mode: ${APPLY_MODES.join(", ")} (default: patch)`],
    ],
    [
      "--on-mismatch <policy>",
      [`mismatch policy: ${MISMATCH_POLICIES.join(", ")} (default: skip)`],
    ],
    [
      "--dry-run",
      ["validate preconditions, form checks, and diff without mutating Chrome"],
    ],
    [
      "--wait-for-load",
      ["wait up to 30 seconds for newly opened tabs to finish loading"],
    ],
    ...PROVENANCE_OPTIONS,
    JSON_OPTION,
    HELP_OPTION,
  ],
  26,
)}

${EXIT_STATUSES}

Example:
  ${PROGRAM} apply --from changes.json --dry-run --json
`;

export const STATUS_HELP = `${PROGRAM} status: print the versions of the command, the extension and the browser

Usage:
  ${PROGRAM} status [--browser <name>] [--pid <pid>] [--socket <path>] [--json]

Thin shorthand for \`${PROGRAM} query --depth meta\`: confirms the full path
from the socket through the native host to the extension works.

${formatOptions([...TARGET_HOST_OPTIONS, JSON_OPTION, HELP_OPTION], 20)}

${EXIT_STATUSES}

Example:
  ${PROGRAM} status
`;

export const INSTALL_HELP = `${PROGRAM} install: link the native host and the extension for this user

Usage:
  ${PROGRAM} install [--dry-run]

Links three files of the package this command belongs to, found from the
command's own location, then prints how to load the extension in Chrome
and Brave:

  - the native host's manifest, into
    ~/${HOME_LAYOUT.hostManifests.chrome}/ and
    ~/${HOME_LAYOUT.hostManifests.brave}/,
    where Google Chrome and Brave look for it;
  - the unpacked extension, at
    \${XDG_DATA_HOME:-~/.local/share}/declarative-tab-groups/extension,
    a path that stays the same when the package is updated.

It makes a missing folder, replaces a link it made before, even one to an
older package, and keeps a link that is already right. When a path holds
anything else (a file, a folder, or a link that is not this tool's), it
says so and changes nothing. It never starts Chrome. macOS only.

${SETUP_OPTIONS_AND_EXITS}

Example:
  ${PROGRAM} install --dry-run
`;

export const UNINSTALL_HELP = `${PROGRAM} uninstall: remove the links install made

Usage:
  ${PROGRAM} uninstall [--dry-run]

Removes the native host's manifest link and the extension's link, when
each is this tool's, to this package or another, and says what it leaves:
anything else at those paths stays. The folders stay too. Remove the
extension in chrome://extensions as well. macOS only.

${SETUP_OPTIONS_AND_EXITS}

Example:
  ${PROGRAM} uninstall
`;

export const WHICH_HELP = `${PROGRAM} which: find a browser window by URL marker, list windows, or resolve an app

Usage:
  ${PROGRAM} which <marker>
  ${PROGRAM} which --list [--urls]
  ${PROGRAM} which resolve --app <app>

Queries each running Chromium-family browser through AppleScript (macOS only)
without launching any stopped browser. Works even without the extension
installed. Output is tab-separated: app, window id, given name, window title
(or name, bundle id, path for resolve).

${formatOptions(
  [
    ["--list", ["print every window of every running supported browser"]],
    ["--urls", ["with --list, print each tab's URL indented with a tab"]],
    ["--app <app>", ["with resolve, a .app bundle path or Spotlight app name"]],
    HELP_OPTION,
  ],
  17,
)}

${exitStatuses(
  "  0  success (a marker match was found, --list ran, or resolve matched one app)",
  "  1  no window matched the marker, or resolve failed",
  "  2  usage error, or the system is not macOS",
)}

Example:
  ${PROGRAM} which --list --urls
`;

export const WAKE_HELP = `${PROGRAM} wake: give a browser a window without taking focus

Usage:
  ${PROGRAM} wake --app <app> [--mode window|launch|off] [--settle <seconds>] [--never-use <app>]...

Resolves <app> by path or Spotlight and ensures it has a window, launching it
in the background only under --mode launch, then waits --settle seconds for
extensions to connect. macOS only (AppleScript).

${formatOptions(
  [
    ["--app <app>", ["a .app bundle path or Spotlight app name (required)"]],
    ["--mode <mode>", ["window (default), launch, or off"]],
    [
      "--settle <seconds>",
      ["seconds to wait after opening or launching (default: 15)"],
    ],
    [
      "--never-use <app>",
      ["an app never to act in, by name, bundle id or path (repeatable)"],
    ],
    HELP_OPTION,
  ],
  23,
)}

${exitStatuses(
  "  0  success; prints app, window id and action (already-open, opened, launched)",
  "  1  the app could not be woken, could not be resolved, or --mode is off",
  "  2  usage error, the app matched --never-use, or the system is not macOS",
)}

Example:
  ${PROGRAM} wake --app "Google Chrome" --mode window
`;

export const FOCUS_HELP = `${PROGRAM} focus: bring the first browser tab matching a URL prefix to the front

Usage:
  ${PROGRAM} focus <url-prefix> [--app <name>]...

Searches running Chromium-family browsers through AppleScript (macOS only)
without launching stopped ones. Makes the first matching tab active, raises
its window, and activates the browser.

${formatOptions(
  [
    [
      "--app <name>",
      [
        "search only this browser (repeatable; defaults to running",
        "Google Chrome, Brave Browser, Chromium, Microsoft Edge,",
        "Vivaldi, Google Chrome Beta, Google Chrome Canary)",
      ],
    ],
    HELP_OPTION,
  ],
  17,
)}

${exitStatuses(
  "  0  a matching tab was focused",
  "  1  no tab matched the prefix in any running candidate browser",
  "  2  usage error, or the system is not macOS",
)}

Example:
  ${PROGRAM} focus https://github.com/owner/repo/pull/12
`;

export const REVIEW_QUEUE_HELP = `${PROGRAM} review-queue: reconcile a review queue into a tab group without taking focus

Usage:
  ${PROGRAM} review-queue [<option>...] [<queue-file>]

Reads a queue of review items (EDN or JSON) from <queue-file> or standard
input, fetches GitHub PR/issue states and open stacks with gh unless
--no-fetch is given, chunks items by topic, and reconciles the named tab
group through ${PROGRAM} query and apply.

${formatOptions(
  [
    ["--chunk-size <n>", ["maximum items per chunk (default: 5)"]],
    [
      "--format <edn|json>",
      ["input and output format (default: json for .json files, else edn)"],
    ],
    ["--no-fetch", ["skip gh state and stack lookups"]],
    ["--chunk-mode <mode>", ["current-only (default) or all-open"]],
    ["--group <title>", ["tab group title (default: Review)"]],
    ["--sound <path>", ["sound played with the Review ready notification"]],
    [
      "--announce-sound <path>",
      ["sound played with the pre-load announcement"],
    ],
    [
      "--announce",
      ["announce what will load, play --announce-sound, and wait 1 s"],
    ],
    [
      "--notify",
      ["play --sound and show the Review ready notification once set"],
    ],
    ["--browser <name>", [`narrow to one browser: ${BROWSERS.join(", ")}`]],
    ["--pid <pid>", ["narrow to one host process ID"]],
    ["--socket <path>", ["connect directly to this Unix socket path"]],
    HELP_OPTION,
  ],
  27,
)}

${exitStatuses(
  EXIT_SUCCESS,
  "  1  runtime or tab-group reconciliation failure",
  "  2  usage error or invalid queue input",
)}

Example:
  ${PROGRAM} review-queue --no-fetch --group Review queue.json
`;
