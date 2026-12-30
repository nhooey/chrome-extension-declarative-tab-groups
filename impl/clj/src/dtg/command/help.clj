(ns dtg.command.help
  "`--help` texts for `declarative-tab-groups` and all 9 subcommands."
  (:require [clojure.string :as str]
            [dtg.command.layout :as layout]
            [dtg.host.guard :as guard]
            [dtg.spec-macros :refer [inline-protocol-schema]]))

(set! *warn-on-reflection* true)

(def ^:private protocol-spec (inline-protocol-schema))
(def ^:private depths (get protocol-spec "depths"))
(def ^:private apply-modes (get protocol-spec "applyModes"))
(def ^:private mismatch-policies (get protocol-spec "mismatchPolicies"))

(def ^String program "declarative-tab-groups")

(defn- pad-end [^String s ^long width]
  (let [rem-n (- width (count s))]
    (if (pos? rem-n)
      (str s (apply str (repeat rem-n \space)))
      s)))

(defn- format-options [entries ^long column-width]
  (let [indent (apply str (repeat column-width \space))]
    (str/join
     "\n"
     (cons "Options:"
           (map (fn [[flag [first-line & rest-lines]]]
                  (str/join
                   "\n"
                   (cons (str "  " (pad-end flag (- column-width 2)) first-line)
                         (map #(str indent %) rest-lines))))
                entries)))))

(defn- exit-statuses [& lines]
  (str/join "\n" (cons "Exit statuses:" lines)))

(def ^:private exit-success "  0  success")

(def ^:private exit-request-failed
  "  1  the request failed (including precondition-failed); error details are on standard error")

(def ^:private exit-setup-failed
  (str "  1  install refused a path that holds something else, changing nothing;\n"
       "     a step could not be carried out; or the system is not macOS"))

(def ^:private exit-request-usage
  "  2  usage error: a bad option, argument, JSON payload, or unusable socket path")

(def ^:private exit-setup-usage
  (str "  2  usage error: a bad option or argument, or a HOME that is not an\n"
       "     absolute path"))

(def ^:private exit-kept-unsubmitted
  "  3  apply succeeded, but skipped tabs that hold an unsubmitted form")

(def ^:private exit-not-connected
  (str "  4  not connected: no host listens on the socket, none answers within 130\n"
       "     seconds, or the host has no connection to the extension, as when\n"
       "     Chrome or Brave is not running"))

(def ^:private request-exit-statuses
  (exit-statuses exit-success
                 exit-request-failed
                 exit-request-usage
                 exit-kept-unsubmitted
                 exit-not-connected))

(def ^:private setup-exit-statuses
  (exit-statuses exit-success
                 exit-setup-failed
                 exit-setup-usage))

(def ^:private all-exit-statuses
  (exit-statuses
   exit-success
   (str "  1  failure: the request failed (including precondition-failed), with\n"
        "     error.code and error.message on standard error; or install refused\n"
        "     a path that holds something else, changing nothing; or a step of\n"
        "     install or uninstall could not be carried out; or not macOS")
   (str "  2  usage error: a bad option, argument or JSON payload, an unusable\n"
        "     socket path, or a HOME that is not an absolute path")
   exit-kept-unsubmitted
   exit-not-connected))

(def ^:private target-host-options
  [["--browser <name>"
    [(str "narrow to one browser: " (str/join ", " guard/browsers) " (only needed when ambiguous)")]]
   ["--pid <pid>"
    ["narrow to one host process ID (only needed when ambiguous)"]]
   ["--socket <path>"
    ["connect directly to this Unix socket path"]]])

(def ^:private provenance-options
  [["--caller <name>"
    ["short caller label recorded in command console history"]]
   ["--reason <text>"
    ["human reason recorded in command console history"]]])

(def ^:private json-option
  ["--json"
   ["print the response exactly as the host sent it; when"
    "no host answers, the not-connected failure the"
    "command makes in its place"]])

(def ^:private help-option
  ["-h, --help" ["print this help"]])

(def ^:private setup-options-and-exits
  (str (format-options [["--dry-run" ["print each step and change nothing"]]
                        help-option]
                       15)
       "\n\n"
       setup-exit-statuses))

(def ^String main-help
  (str program ": query and declaratively reconcile Google Chrome and Brave windows, tab groups, and tabs\n\n"
       "Usage:\n"
       "  " program " <command> [<option>...]\n"
       "  " program " --help | --version\n\n"
       "Commands:\n"
       "  query         query windows, tab groups, and tabs with projection and JsonLogic filtering\n"
       "  apply         reconcile declarative window, group, and tab changes without taking focus\n"
       "  status        print the versions of the command, the extension and the browser\n"
       "  install       link the native host and the extension for this user\n"
       "  uninstall     remove those links\n"
       "  which         find a Chromium-family window by URL marker, list windows, or resolve an app\n"
       "  wake          give a Chromium-family browser a window without taking focus\n"
       "  focus         bring the first Chromium-family tab matching a URL prefix to the front\n"
       "  review-queue  reconcile a review queue into a tab group without taking focus\n\n"
       (format-options
        [["-h, --help"
          [(str "print this help; \"" program " <command> --help\" prints a")
           "command's own help"]]
         ["--version" ["print the command's version"]]]
        15)
       "\n\n"
       "The commands query, apply and status discover live native-messaging hosts\n"
       "under ${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/\n"
       "(or use --socket / $DECLARATIVE_TAB_GROUPS_SOCKET directly). When one host\n"
       "matches, it is used automatically; when several match, the command fails\n"
       "and lists the flags needed to disambiguate (--browser, --pid, or --socket).\n"
       "Every request speaks protocol 2 and waits at most 130 seconds without\n"
       "starting any browser or retrying.\n\n"
       all-exit-statuses
       "\n\n"
       "Example:\n"
       "  " program " query --depth tabs --json\n"))

(def ^String query-help
  (str program " query: inspect windows, tab groups, and tabs\n\n"
       "Usage:\n"
       "  " program " query [<option>...]\n\n"
       "Returns the browser's { Window -> Group | Tab } tree in deterministic order\n"
       "with optional depth truncation, per-node field projection, and JsonLogic\n"
       "where predicates.\n\n"
       (format-options
        (concat
         target-host-options
         [["--depth <depth>" [(str "tree depth: " (str/join ", " depths) " (default: tabs)")]]
          ["--include-window-fields <csv>" ["comma-separated window fields to include"]]
          ["--exclude-window-fields <csv>" ["comma-separated window fields to exclude"]]
          ["--include-group-fields <csv>" ["comma-separated group fields to include"]]
          ["--exclude-group-fields <csv>" ["comma-separated group fields to exclude"]]
          ["--include-tab-fields <csv>" ["comma-separated tab fields to include (include 'form' for form checks)"]]
          ["--exclude-tab-fields <csv>" ["comma-separated tab fields to exclude"]]
          ["--where <json>" ["inline JSON object { window?, group?, tab? } of JsonLogic rules"]]
          ["--where-from <file>" ["read the where JSON object from <file>, or - for standard input"]]
          ["--no-prune-empty" ["keep empty windows/groups when where filters deeper nodes"]]]
         provenance-options
         [json-option help-option])
        33)
       "\n\n"
       request-exit-statuses
       "\n\n"
       "Example:\n"
       "  " program " query --depth groups --json\n"))

(def ^String apply-help
  (str program " apply: reconcile declarative browser changes without taking focus\n\n"
       "Usage:\n"
       "  " program " apply --from <file> [<option>...]\n\n"
       "Reads an apply payload JSON object (either a full protocol 2 apply request\n"
       "or a shorthand object holding changes / require / mode / onMismatch /\n"
       "dryRun / waitForLoad / meta) from <file>, or standard input when <file> is -.\n"
       "CLI flags override matching top-level fields.\n\n"
       (format-options
        (concat
         target-host-options
         [["--from <file>" ["read the apply JSON payload from <file>, or - for stdin (required)"]]
          ["--mode <mode>" [(str "default change mode: " (str/join ", " apply-modes) " (default: patch)")]]
          ["--on-mismatch <policy>" [(str "mismatch policy: " (str/join ", " mismatch-policies) " (default: skip)")]]
          ["--dry-run" ["validate preconditions, form checks, and diff without mutating Chrome"]]
          ["--wait-for-load" ["wait up to 30 seconds for newly opened tabs to finish loading"]]]
         provenance-options
         [json-option help-option])
        26)
       "\n\n"
       request-exit-statuses
       "\n\n"
       "Example:\n"
       "  " program " apply --from changes.json --dry-run --json\n"))

(def ^String status-help
  (str program " status: print the versions of the command, the extension and the browser\n\n"
       "Usage:\n"
       "  " program " status [--browser <name>] [--pid <pid>] [--socket <path>] [--json]\n\n"
       "Thin shorthand for `" program " query --depth meta`: confirms the full path\n"
       "from the socket through the native host to the extension works.\n\n"
       (format-options (concat target-host-options [json-option help-option]) 20)
       "\n\n"
       request-exit-statuses
       "\n\n"
       "Example:\n"
       "  " program " status\n"))

(def ^String install-help
  (str program " install: link the native host and the extension for this user\n\n"
       "Usage:\n"
       "  " program " install [--dry-run]\n\n"
       "Links three files of the package this command belongs to, found from the\n"
       "command's own location, then prints how to load the extension in Chrome\n"
       "and Brave:\n\n"
       "  - the native host's manifest, into\n"
       "    ~/" (get-in layout/home-layout ["hostManifests" "chrome"]) "/ and\n"
       "    ~/" (get-in layout/home-layout ["hostManifests" "brave"]) "/,\n"
       "    where Google Chrome and Brave look for it;\n"
       "  - the unpacked extension, at\n"
       "    ${XDG_DATA_HOME:-~/.local/share}/declarative-tab-groups/extension,\n"
       "    a path that stays the same when the package is updated.\n\n"
       "It makes a missing folder, replaces a link it made before, even one to an\n"
       "older package, and keeps a link that is already right. When a path holds\n"
       "anything else (a file, a folder, or a link that is not this tool's), it\n"
       "says so and changes nothing. It never starts Chrome. macOS only.\n\n"
       setup-options-and-exits
       "\n\n"
       "Example:\n"
       "  " program " install --dry-run\n"))

(def ^String uninstall-help
  (str program " uninstall: remove the links install made\n\n"
       "Usage:\n"
       "  " program " uninstall [--dry-run]\n\n"
       "Removes the native host's manifest link and the extension's link, when\n"
       "each is this tool's, to this package or another, and says what it leaves:\n"
       "anything else at those paths stays. The folders stay too. Remove the\n"
       "extension in chrome://extensions as well. macOS only.\n\n"
       setup-options-and-exits
       "\n\n"
       "Example:\n"
       "  " program " uninstall\n"))

(def ^String which-help
  (str program " which: find a browser window by URL marker, list windows, or resolve an app\n\n"
       "Usage:\n"
       "  " program " which <marker>\n"
       "  " program " which --list [--urls]\n"
       "  " program " which resolve --app <app>\n\n"
       "Queries each running Chromium-family browser through AppleScript (macOS only)\n"
       "without launching any stopped browser. Works even without the extension\n"
       "installed. Output is tab-separated: app, window id, given name, window title\n"
       "(or name, bundle id, path for resolve).\n\n"
       (format-options
        [["--list" ["print every window of every running supported browser"]]
         ["--urls" ["with --list, print each tab's URL indented with a tab"]]
         ["--app <app>" ["with resolve, a .app bundle path or Spotlight app name"]]
         help-option]
        17)
       "\n\n"
       (exit-statuses
        "  0  success (a marker match was found, --list ran, or resolve matched one app)"
        "  1  no window matched the marker, or resolve failed"
        "  2  usage error, or the system is not macOS")
       "\n\n"
       "Example:\n"
       "  " program " which --list --urls\n"))

(def ^String wake-help
  (str program " wake: give a browser a window without taking focus\n\n"
       "Usage:\n"
       "  " program " wake --app <app> [--mode window|launch|off] [--settle <seconds>] [--never-use <app>]...\n\n"
       "Resolves <app> by path or Spotlight and ensures it has a window, launching it\n"
       "in the background only under --mode launch, then waits --settle seconds for\n"
       "extensions to connect. macOS only (AppleScript).\n\n"
       (format-options
        [["--app <app>" ["a .app bundle path or Spotlight app name (required)"]]
         ["--mode <mode>" ["window (default), launch, or off"]]
         ["--settle <seconds>" ["seconds to wait after opening or launching (default: 15)"]]
         ["--never-use <app>" ["an app never to act in, by name, bundle id or path (repeatable)"]]
         help-option]
        23)
       "\n\n"
       (exit-statuses
        "  0  success; prints app, window id and action (already-open, opened, launched)"
        "  1  the app could not be woken, could not be resolved, or --mode is off"
        "  2  usage error, the app matched --never-use, or the system is not macOS")
       "\n\n"
       "Example:\n"
       "  " program " wake --app \"Google Chrome\" --mode window\n"))

(def ^String focus-help
  (str program " focus: bring the first browser tab matching a URL prefix to the front\n\n"
       "Usage:\n"
       "  " program " focus <url-prefix> [--app <name>]...\n\n"
       "Searches running Chromium-family browsers through AppleScript (macOS only)\n"
       "without launching stopped ones. Makes the first matching tab active, raises\n"
       "its window, and activates the browser.\n\n"
       (format-options
        [["--app <name>"
          ["search only this browser (repeatable; defaults to running"
           "Google Chrome, Brave Browser, Chromium, Microsoft Edge,"
           "Vivaldi, Google Chrome Beta, Google Chrome Canary)"]]
         help-option]
        17)
       "\n\n"
       (exit-statuses
        "  0  a matching tab was focused"
        "  1  no tab matched the prefix in any running candidate browser"
        "  2  usage error, or the system is not macOS")
       "\n\n"
       "Example:\n"
       "  " program " focus https://github.com/owner/repo/pull/12\n"))

(def ^String review-queue-help
  (str program " review-queue: reconcile a review queue into a tab group without taking focus\n\n"
       "Usage:\n"
       "  " program " review-queue [<option>...] [<queue-file>]\n\n"
       "Reads a queue of review items (EDN or JSON) from <queue-file> or standard\n"
       "input, fetches GitHub PR/issue states and open stacks with gh unless\n"
       "--no-fetch is given, chunks items by topic, and reconciles the named tab\n"
       "group through " program " query and apply.\n\n"
       (format-options
        [["--chunk-size <n>" ["maximum items per chunk (default: 5)"]]
         ["--format <edn|json>" ["input and output format (default: json for .json files, else edn)"]]
         ["--no-fetch" ["skip gh state and stack lookups"]]
         ["--chunk-mode <mode>" ["current-only (default) or all-open"]]
         ["--group <title>" ["tab group title (default: Review)"]]
         ["--sound <path>" ["sound played with the Review ready notification"]]
         ["--announce-sound <path>" ["sound played with the pre-load announcement"]]
         ["--announce" ["announce what will load, play --announce-sound, and wait 1 s"]]
         ["--notify" ["play --sound and show the Review ready notification once set"]]
         ["--browser <name>" [(str "narrow to one browser: " (str/join ", " guard/browsers))]]
         ["--pid <pid>" ["narrow to one host process ID"]]
         ["--socket <path>" ["connect directly to this Unix socket path"]]
         help-option]
        27)
       "\n\n"
       (exit-statuses
        exit-success
        "  1  runtime or tab-group reconciliation failure"
        "  2  usage error or invalid queue input")
       "\n\n"
       "Example:\n"
       "  " program " review-queue --no-fetch --group Review queue.json\n"))
