(ns dtg.command.arguments
  "Pure CLI argument parser for `declarative-tab-groups` and its 9 subcommands,
  backed by `babashka.cli`."
  (:require [babashka.cli :as cli]
            [clojure.string :as str]
            [dtg.command.help :as help]
            [dtg.command.review-queue :as rq-edge]
            [dtg.command.which :as which]
            [dtg.host.guard :as guard]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [dtg.review-queue-core :as rq]))

(set! *warn-on-reflection* true)

(def ^:private ^:const max-safe-integer 9007199254740991)

(defn- option-token? [^String arg]
  (and (str/starts-with? arg "-")
       (not= arg "-")))

(defn- short-option-before-terminator [args]
  (loop [xs args]
    (when (seq xs)
      (let [^String a (first xs)]
        (cond
          (= a "--") nil
          (and (str/starts-with? a "-")
               (not (str/starts-with? a "--"))
               (not= a "-")) a
          :else (recur (rest xs)))))))

(defn- scan [args spec-map]
  (if-let [bad-short (short-option-before-terminator args)]
    {:ok false :message (str "unknown option " bad-short)}
    (let [cli-spec (into {}
                         (map (fn [[flag-name kind]]
                                [(keyword (subs flag-name 2))
                                 (if (= kind :flag)
                                   {:coerce :boolean :collect []}
                                   {:collect []})]))
                         spec-map)
          parsed-res (try
                       {:ok true
                        :parsed (cli/parse-args (vec args)
                                                {:spec cli-spec
                                                 :restrict true})}
                       (catch Throwable t
                         {:ok false
                          :message (or (ex-message t) "invalid arguments")}))]
      (if-not (:ok parsed-res)
        parsed-res
        (let [{:keys [opts] :as parsed} (:parsed parsed-res)
              positionals (vec (or (:args parsed) []))]
          (loop [entries (seq opts)
                 single-opts {}
                 repeated-opts {}]
            (if (empty? entries)
              {:ok true
               :value {:options single-opts
                       :repeated repeated-opts
                       :positionals positionals}}
              (let [[kw vals-vec] (first entries)
                    flag-name (str "--" (name kw))
                    kind (get spec-map flag-name)]
                (cond
                  (nil? kind)
                  {:ok false :message (str "unknown option " flag-name)}

                  (and (not= kind :repeatable) (> (count vals-vec) 1))
                  {:ok false :message (str flag-name " is given more than once")}

                  (= kind :flag)
                  (if (every? true? vals-vec)
                    (recur (rest entries) (assoc single-opts flag-name true) repeated-opts)
                    {:ok false :message (str "Option '" flag-name "' does not take an argument")})

                  (some boolean? vals-vec)
                  {:ok false :message (str "Option '" flag-name "' argument missing")}

                  (= kind :repeatable)
                  (recur (rest entries) single-opts (assoc repeated-opts flag-name (mapv str vals-vec)))

                  :else
                  (recur (rest entries) (assoc single-opts flag-name (str (first vals-vec))) repeated-opts))))))))))

(def ^:private subcommand-entries
  [["query"
    {:help help/query-help
     :spec {"--browser" :value
            "--pid" :value
            "--socket" :value
            "--depth" :value
            "--include-window-fields" :value
            "--exclude-window-fields" :value
            "--include-group-fields" :value
            "--exclude-group-fields" :value
            "--include-tab-fields" :value
            "--exclude-tab-fields" :value
            "--where" :value
            "--where-from" :value
            "--no-prune-empty" :flag
            "--caller" :value
            "--reason" :value
            "--json" :flag}}]
   ["apply"
    {:help help/apply-help
     :spec {"--browser" :value
            "--pid" :value
            "--socket" :value
            "--from" :value
            "--mode" :value
            "--on-mismatch" :value
            "--dry-run" :flag
            "--wait-for-load" :flag
            "--caller" :value
            "--reason" :value
            "--json" :flag}}]
   ["status"
    {:help help/status-help
     :spec {"--browser" :value
            "--pid" :value
            "--socket" :value
            "--json" :flag}}]
   ["install"
    {:help help/install-help
     :spec {"--dry-run" :flag}}]
   ["uninstall"
    {:help help/uninstall-help
     :spec {"--dry-run" :flag}}]
   ["which"
    {:help help/which-help
     :spec {"--list" :flag
            "--urls" :flag
            "--app" :value}}]
   ["wake"
    {:help help/wake-help
     :spec {"--app" :value
            "--mode" :value
            "--settle" :value
            "--never-use" :repeatable}}]
   ["focus"
    {:help help/focus-help
     :spec {"--app" :repeatable}}]
   ["review-queue"
    {:help help/review-queue-help
     :spec {"--chunk-size" :value
            "--format" :value
            "--no-fetch" :flag
            "--chunk-mode" :value
            "--group" :value
            "--sound" :value
            "--announce-sound" :value
            "--announce" :flag
            "--notify" :flag
            "--browser" :value
            "--pid" :value
            "--socket" :value}}]])

(def subcommands
  (into (array-map) subcommand-entries))

(defn- one-of? [allowed v]
  (boolean (some #(= % v) allowed)))

(defn- parse-positive-int [raw]
  (when (and (string? raw) (some? (re-matches #"[1-9]\d*" raw)))
    (try
      (let [v (Long/parseLong raw)]
        (when (<= 1 v max-safe-integer)
          v))
      (catch NumberFormatException _
        nil))))

(defn- string-opt [scanned flag-name]
  (let [v (get-in scanned [:options flag-name])]
    (when (string? v) v)))

(defn- flag-opt? [scanned flag-name]
  (true? (get-in scanned [:options flag-name])))

(defn- repeated-opt [scanned flag-name]
  (vec (get-in scanned [:repeated flag-name] [])))

(defn- usage [message subcommand]
  {:kind :usage-error
   :message message
   :subcommand subcommand})

(defn- asks-for-help? [args]
  (let [before-sep (take-while #(not= % "--") args)]
    (boolean (some #(or (= % "--help") (= % "-h")) before-sep))))

(defn- parse-target [scanned subcommand]
  (let [raw-browser (string-opt scanned "--browser")
        raw-pid (string-opt scanned "--pid")
        parsed-pid (when (some? raw-pid) (parse-positive-int raw-pid))
        sock (string-opt scanned "--socket")]
    (cond
      (and (some? raw-browser) (not (one-of? guard/browsers raw-browser)))
      {:ok false
       :error (usage (str "--browser must be one of " (str/join ", " guard/browsers)
                          ", not " (json/write-json raw-browser))
                     subcommand)}

      (and (some? raw-pid) (nil? parsed-pid))
      {:ok false
       :error (usage (str "--pid must be a positive integer, not " (json/write-json raw-pid))
                     subcommand)}

      (and (some? sock) (or (some? raw-browser) (some? parsed-pid)))
      {:ok false
       :error (usage "--socket cannot be combined with --browser or --pid" subcommand)}

      :else
      {:ok true
       :value (cond-> {}
                (some? raw-browser) (assoc :browser raw-browser)
                (some? parsed-pid) (assoc :pid parsed-pid)
                (some? sock) (assoc :socket sock))})))

(defn- parse-meta [scanned]
  (let [caller (string-opt scanned "--caller")
        reason (string-opt scanned "--reason")]
    (when (or (some? caller) (some? reason))
      (cond-> {}
        (some? caller) (assoc "caller" caller)
        (some? reason) (assoc "reason" reason)))))

(defn- parse-csv-fields [raw allowed opt-name]
  (let [items (->> (str/split raw #"," -1)
                   (map str/trim)
                   (remove #(= % ""))
                   vec)]
    (if (empty? items)
      {:ok false
       :error (usage (str opt-name " must list at least one field") "query")}
      (if-let [bad (first (remove #(one-of? allowed %) items))]
        {:ok false
         :error (usage (str opt-name " contains unknown field " (json/write-json bad)
                            "; allowed: " (str/join ", " allowed))
                       "query")}
        {:ok true :value items}))))

(defn- parse-projection [scanned inc-flag exc-flag allowed]
  (let [raw-inc (string-opt scanned inc-flag)
        raw-exc (string-opt scanned exc-flag)]
    (cond
      (and (some? raw-inc) (some? raw-exc))
      {:ok false
       :error (usage (str inc-flag " and " exc-flag " cannot both be given") "query")}

      (some? raw-inc)
      (let [p (parse-csv-fields raw-inc allowed inc-flag)]
        (if (:ok p)
          {:ok true :value {"include" (:value p)}}
          p))

      (some? raw-exc)
      (let [p (parse-csv-fields raw-exc allowed exc-flag)]
        (if (:ok p)
          {:ok true :value {"exclude" (:value p)}}
          p))

      :else
      {:ok true :value nil})))

(defn- parse-query [scanned target]
  (let [pos (:positionals scanned)
        raw-depth (string-opt scanned "--depth")]
    (cond
      (seq pos)
      (usage (str "query takes no arguments, but was given " (json/write-json (first pos))) "query")

      (and (some? raw-depth) (not (one-of? proto/depths raw-depth)))
      (usage (str "--depth must be one of " (str/join ", " proto/depths)
                  ", not " (json/write-json raw-depth))
             "query")

      :else
      (let [win-p (parse-projection scanned "--include-window-fields" "--exclude-window-fields" proto/window-fields)]
        (if-not (:ok win-p)
          (:error win-p)
          (let [grp-p (parse-projection scanned "--include-group-fields" "--exclude-group-fields" proto/group-fields)]
            (if-not (:ok grp-p)
              (:error grp-p)
              (let [tab-p (parse-projection scanned "--include-tab-fields" "--exclude-tab-fields" proto/tab-fields)]
                (if-not (:ok tab-p)
                  (:error tab-p)
                  (let [where-inline (string-opt scanned "--where")
                        where-from (string-opt scanned "--where-from")]
                    (if (and (some? where-inline) (some? where-from))
                      (usage "--where and --where-from cannot both be given" "query")
                      (let [fields (cond-> {}
                                     (some? (:value win-p)) (assoc "window" (:value win-p))
                                     (some? (:value grp-p)) (assoc "group" (:value grp-p))
                                     (some? (:value tab-p)) (assoc "tab" (:value tab-p)))
                            where (cond
                                    (some? where-inline) {:kind :inline :text where-inline}
                                    (some? where-from) {:kind :file :path where-from}
                                    :else nil)
                            meta-map (parse-meta scanned)]
                        {:kind :run
                         :command (cond-> (merge {:command "query"
                                                  :json (flag-opt? scanned "--json")}
                                                 target)
                                    (some? raw-depth) (assoc :depth raw-depth)
                                    (seq fields) (assoc :fields fields)
                                    (some? where) (assoc :where where)
                                    (flag-opt? scanned "--no-prune-empty") (assoc :prune-empty false)
                                    (some? meta-map) (assoc :meta meta-map))}))))))))))))

(defn- parse-apply [scanned target]
  (let [pos (:positionals scanned)
        from (string-opt scanned "--from")
        raw-mode (string-opt scanned "--mode")
        raw-mismatch (string-opt scanned "--on-mismatch")]
    (cond
      (seq pos)
      (usage (str "apply takes no arguments, but was given " (json/write-json (first pos))) "apply")

      (or (nil? from) (= from ""))
      (usage "apply needs --from <file>" "apply")

      (and (some? raw-mode) (not (one-of? proto/apply-modes raw-mode)))
      (usage (str "--mode must be one of " (str/join ", " proto/apply-modes)
                  ", not " (json/write-json raw-mode))
             "apply")

      (and (some? raw-mismatch) (not (one-of? proto/mismatch-policies raw-mismatch)))
      (usage (str "--on-mismatch must be one of " (str/join ", " proto/mismatch-policies)
                  ", not " (json/write-json raw-mismatch))
             "apply")

      :else
      (let [meta-map (parse-meta scanned)]
        {:kind :run
         :command (cond-> (merge {:command "apply"
                                  :from from
                                  :dry-run (flag-opt? scanned "--dry-run")
                                  :wait-for-load (flag-opt? scanned "--wait-for-load")
                                  :json (flag-opt? scanned "--json")}
                                 target)
                    (some? raw-mode) (assoc :mode raw-mode)
                    (some? raw-mismatch) (assoc :on-mismatch raw-mismatch)
                    (some? meta-map) (assoc :meta meta-map))}))))

(defn- parse-status [scanned target]
  (let [pos (:positionals scanned)]
    (if (seq pos)
      (usage (str "status takes no arguments, but was given " (json/write-json (first pos))) "status")
      {:kind :run
       :command (merge {:command "status"
                        :json (flag-opt? scanned "--json")}
                       target)})))

(defn- parse-setup [cmd-name]
  (fn [scanned]
    (let [pos (:positionals scanned)]
      (if (seq pos)
        (usage (str cmd-name " takes no arguments, but was given " (json/write-json (first pos)))
               cmd-name)
        {:kind :run
         :command {:command cmd-name
                   :dry-run (flag-opt? scanned "--dry-run")}}))))

(defn- parse-which [scanned]
  (let [list? (flag-opt? scanned "--list")
        urls? (flag-opt? scanned "--urls")
        app (string-opt scanned "--app")
        pos (:positionals scanned)]
    (cond
      (= "resolve" (first pos))
      (cond
        (> (count pos) 1)
        (usage (str "which resolve takes no extra arguments, but was given "
                    (json/write-json (second pos)))
               "which")

        (or list? urls?)
        (usage "which resolve cannot be combined with --list or --urls" "which")

        (or (nil? app) (= app ""))
        (usage "which resolve needs --app <app>" "which")

        :else
        {:kind :run
         :command {:command "which"
                   :action {:mode :resolve :app app}}})

      (some? app)
      (usage "--app is only valid with `which resolve`" "which")

      list?
      (if (seq pos)
        (usage (str "which --list takes no arguments, but was given "
                    (json/write-json (first pos)))
               "which")
        {:kind :run
         :command {:command "which"
                   :action {:mode :list :urls urls?}}})

      urls?
      (usage "--urls requires --list" "which")

      (or (not= 1 (count pos)) (= "" (first pos)))
      (usage "which needs <marker>, --list, or `resolve --app <app>`" "which")

      :else
      {:kind :run
       :command {:command "which"
                 :action {:mode :marker :marker (first pos)}}})))

(defn- parse-non-neg-double [raw]
  (when (and (string? raw) (not (str/blank? raw)))
    (try
      (let [d (Double/parseDouble (str/trim raw))]
        (when (and (Double/isFinite d) (>= d 0.0))
          d))
      (catch NumberFormatException _
        nil))))

(defn- parse-wake [scanned]
  (let [pos (:positionals scanned)
        app (string-opt scanned "--app")
        raw-mode (or (string-opt scanned "--mode") which/default-wake-mode)
        raw-settle (string-opt scanned "--settle")
        parsed-settle (if (nil? raw-settle)
                        which/settle-seconds
                        (parse-non-neg-double raw-settle))]
    (cond
      (seq pos)
      (usage (str "wake takes no arguments, but was given " (json/write-json (first pos))) "wake")

      (or (nil? app) (= app ""))
      (usage "wake needs --app <app>" "wake")

      (not (one-of? which/wake-modes raw-mode))
      (usage (str "--mode must be one of " (str/join ", " which/wake-modes)
                  ", not " (json/write-json raw-mode))
             "wake")

      (nil? parsed-settle)
      (usage (str "--settle must be a non-negative number, not " (json/write-json raw-settle))
             "wake")

      :else
      {:kind :run
       :command {:command "wake"
                 :options {:app app
                           :mode raw-mode
                           :settle parsed-settle
                           :never-use (repeated-opt scanned "--never-use")}}})))

(defn- parse-focus [scanned]
  (let [pos (:positionals scanned)]
    (cond
      (or (empty? pos) (= "" (first pos)))
      (usage "focus needs <url-prefix>" "focus")

      (> (count pos) 1)
      (usage (str "focus takes one <url-prefix>, but was given " (json/write-json (second pos)))
             "focus")

      :else
      {:kind :run
       :command {:command "focus"
                 :options {:prefix (first pos)
                           :apps (repeated-opt scanned "--app")}}})))

(defn- parse-review-queue [scanned target]
  (let [pos (:positionals scanned)
        raw-chunk-size (string-opt scanned "--chunk-size")
        parsed-chunk (if (nil? raw-chunk-size)
                       rq-edge/default-chunk-size
                       (parse-positive-int raw-chunk-size))
        raw-format (string-opt scanned "--format")
        raw-chunk-mode (or (string-opt scanned "--chunk-mode") rq-edge/default-chunk-mode)]
    (cond
      (> (count pos) 1)
      (usage (str "review-queue takes at most one queue file, but was given "
                  (json/write-json (second pos)))
             "review-queue")

      (nil? parsed-chunk)
      (usage (str "--chunk-size must be a positive integer, not " (json/write-json raw-chunk-size))
             "review-queue")

      (and (some? raw-format) (not (one-of? rq/queue-formats raw-format)))
      (usage (str "--format must be one of " (str/join ", " rq/queue-formats)
                  ", not " (json/write-json raw-format))
             "review-queue")

      (not (one-of? rq/chunk-modes raw-chunk-mode))
      (usage (str "--chunk-mode must be one of " (str/join ", " rq/chunk-modes)
                  ", not " (json/write-json raw-chunk-mode))
             "review-queue")

      :else
      (let [file (first pos)]
        {:kind :run
         :command {:command "review-queue"
                   :options (cond-> (merge {:chunk-size parsed-chunk
                                            :no-fetch (flag-opt? scanned "--no-fetch")
                                            :chunk-mode raw-chunk-mode
                                            :group (or (string-opt scanned "--group") rq-edge/default-group)
                                            :sound (or (string-opt scanned "--sound") rq-edge/default-sound)
                                            :announce-sound (or (string-opt scanned "--announce-sound")
                                                                rq-edge/default-announce-sound)
                                            :announce (flag-opt? scanned "--announce")
                                            :notify (flag-opt? scanned "--notify")}
                                           target)
                              (some? file) (assoc :file file)
                              (some? raw-format) (assoc :format raw-format))}}))))

(defn- with-target [subcommand parser-fn]
  (fn [scanned]
    (let [t (parse-target scanned subcommand)]
      (if (:ok t)
        (parser-fn scanned (:value t))
        (:error t)))))

(def ^:private subcommand-parsers
  {"query" (with-target "query" parse-query)
   "apply" (with-target "apply" parse-apply)
   "status" (with-target "status" parse-status)
   "install" (parse-setup "install")
   "uninstall" (parse-setup "uninstall")
   "which" parse-which
   "wake" parse-wake
   "focus" parse-focus
   "review-queue" (with-target "review-queue" parse-review-queue)})

(defn- format-list ^String [items]
  (let [v (vec items)
        n (count v)]
    (if (<= n 1)
      (or (first v) "")
      (str (str/join ", " (subvec v 0 (dec n))) " or " (peek v)))))

(def ^:private command-names-str
  (format-list (map first subcommand-entries)))

(defn parse-arguments
  "Parses CLI `args` into `{:kind :help|:version|:run|:usage-error ...}`."
  [args]
  (if (empty? args)
    (usage (str "a command is needed: " command-names-str) nil)
    (let [first-arg (first args)
          rest-args (rest args)]
      (cond
        (or (= first-arg "--help") (= first-arg "-h"))
        {:kind :help :text help/main-help}

        (= first-arg "--version")
        (if (empty? rest-args)
          {:kind :version}
          (usage "--version takes no arguments" nil))

        (contains? subcommands first-arg)
        (let [{:keys [help spec]} (get subcommands first-arg)]
          (if (asks-for-help? rest-args)
            {:kind :help :text help}
            (let [sc (scan rest-args spec)]
              (if (:ok sc)
                ((get subcommand-parsers first-arg) (:value sc))
                (usage (:message sc) first-arg)))))

        (option-token? first-arg)
        (usage (str "unknown option " first-arg) nil)

        :else
        (usage (str "unknown command " (json/write-json first-arg)
                    "; the commands are " command-names-str)
               nil)))))

(defn usage-text
  "Formats a usage error message with the appropriate `--help` hint."
  ^String [message subcommand]
  (str help/program ": " message "\n"
       "Run \"" (if (nil? subcommand)
                  help/program
                  (str help/program " " subcommand))
       " --help\" for usage.\n"))
