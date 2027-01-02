(ns dtg.command.help
  "`--help` texts for `declarative-tab-groups` and its built-in subcommands."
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
       "  query      query windows, tab groups, and tabs with projection and JsonLogic filtering\n"
       "  apply      reconcile declarative window, group, and tab changes without taking focus\n"
       "  status     print the versions of the command, the extension and the browser\n"
       "  install    link the native host and the extension for this user\n"
       "  uninstall  remove those links\n\n"
       "Any other subcommand <name> dispatches to " program "-<name> on PATH when present\n"
       "(setting DECLARATIVE_TAB_GROUPS_BIN to this executable).\n\n"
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
