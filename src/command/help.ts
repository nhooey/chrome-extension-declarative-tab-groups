// The command's `--help` texts, for the command and for each subcommand.

import { BROWSERS } from "../host/guard.ts";
import { COLORS } from "../protocol/index.ts";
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
  "  1  the request failed; error.code and error.message are on standard error";

const EXIT_SETUP_FAILED = `  1  install refused a path that holds something else, changing nothing;
     a step could not be carried out; or the system is not macOS`;

const EXIT_REQUEST_USAGE =
  "  2  usage error: a bad option, argument or URL, or an unusable socket path";

const EXIT_SETUP_USAGE = `  2  usage error: a bad option or argument, or a HOME that is not an
     absolute path`;

const EXIT_KEPT_UNSUBMITTED =
  "  3  set succeeded, but kept open tabs that hold an unsubmitted form";

const EXIT_NOT_CONNECTED = `  4  not connected: no host listens on the socket, none answers within 130
     seconds, or the host has no connection to the extension, as when
     Chrome is not running`;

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
  `  1  failure: the request failed, with error.code and error.message on
     standard error; or install refused a path that holds something else,
     changing nothing; or a step of install or uninstall could not be
     carried out; or the system is not macOS`,
  `  2  usage error: a bad option, argument or URL, an unusable socket path,
     or a HOME that is not an absolute path`,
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

const GROUP_OPTION: OptionEntry = [
  "--group <title>",
  ["the group's title, matched exactly (required)"],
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

export const MAIN_HELP = `${PROGRAM}: set or read the tabs of a named Google Chrome or Brave tab group

Usage:
  ${PROGRAM} <command> [<option>...]
  ${PROGRAM} --help | --version

Commands:
  set           make a group hold exactly the given pages, in order
  get           print a group's pages, one URL per line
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

The commands set, get and status discover live native-messaging hosts under
\${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/ (or use
--socket / $DECLARATIVE_TAB_GROUPS_SOCKET directly). When one host matches,
it is used automatically; when several match, the command fails and lists
the flags needed to disambiguate (--browser, --pid, or --socket). It waits
at most 130 seconds for the answer, never starts Chrome, Brave or any other
program, and never retries.

${ALL_EXIT_STATUSES}

Example:
  ${PROGRAM} set --group Reading https://example.com/ https://example.org/
`;

export const SET_HELP = `${PROGRAM} set: make a named tab group hold exactly the given pages

Usage:
  ${PROGRAM} set --group <title> [<option>...] [<url>...]

The group then holds one fresh tab per URL, in order, after its status page
when that is on. No window is raised or focused and no new tab is made
active. With no URL the group is emptied. A tab holding a form the user has
not submitted is kept open, and listed.

${formatOptions(
  [
    ...TARGET_HOST_OPTIONS,
    GROUP_OPTION,
    ["--color <colour>", [`the group's colour: ${COLORS.join(", ")}`]],
    [
      "--create-window",
      [
        "when the group is new and no window can hold it, open",
        "one for it, unfocused, instead of failing",
      ],
    ],
    ["--status-page", ["show the group's status page for this request"]],
    [
      "--no-status-page",
      ["leave it out; with neither, the extension's setting", "decides"],
    ],
    [
      "--urls-from <file>",
      [
        "read the URLs one per line from <file>, or from",
        "standard input when <file> is -; blank lines are",
        "ignored; not together with <url> arguments",
      ],
    ],
    JSON_OPTION,
    HELP_OPTION,
  ],
  23,
)}

Each URL begins with http://, https:// or file://.

${EXIT_STATUSES}

Example:
  printf '%s\\n' https://example.com/ https://example.org/ |
    ${PROGRAM} set --group Reading --color blue --urls-from -
`;

export const GET_HELP = `${PROGRAM} get: print a named tab group's pages

Usage:
  ${PROGRAM} get --group <title> [--browser <name>] [--pid <pid>] [--socket <path>] [--json]

Prints the URL of each of the group's tabs, one per line, in order, without
the extension's own pages.

${formatOptions([...TARGET_HOST_OPTIONS, GROUP_OPTION, JSON_OPTION, HELP_OPTION], 20)}

${EXIT_STATUSES}

Example:
  ${PROGRAM} get --group Reading
`;

export const STATUS_HELP = `${PROGRAM} status: print the versions of the command, the extension and the browser

Usage:
  ${PROGRAM} status [--browser <name>] [--pid <pid>] [--socket <path>] [--json]

An answer shows that the whole path, from the socket through the host to the
extension, works.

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
group through ${PROGRAM} get and set.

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
