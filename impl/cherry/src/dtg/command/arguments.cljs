(ns dtg.command.arguments
  "Pure CLI argument parser backed by Node 26 `node:util` `parseArgs`."
  (:require ["node:util" :refer [parseArgs]]
            [clojure.string :as str]
            [dtg.command.help :as help]
            [dtg.command.review-queue :as rq]
            [dtg.command.which :as which]
            [dtg.host.guard :as guard]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [dtg.review-queue-core :as rq-core]))

(def usage-text help/usage-text)

(defn- option-arg? [arg]
  (and (str/starts-with? arg "-") (not= arg "-")))

(defn- scan [args spec]
  (let [parse-opts (js/Object.fromEntries
                    (clj->js
                     (mapv (fn [[flag-name kind]]
                             [(subs flag-name 2)
                              (if (= kind "flag")
                                {"type" "boolean"}
                                {"type" "string" "multiple" true})])
                           spec)))
        parsed-res (try
                     {:ok true
                      :parsed (parseArgs #js {:args (clj->js (vec args))
                                              :options parse-opts
                                              :strict true
                                              :allowPositionals true
                                              :tokens true})}
                     (catch :default err
                       {:ok false
                        :message (or (ex-message err) (str err))}))]
    (if-not (:ok parsed-res)
      parsed-res
      (let [parsed (:parsed parsed-res)
            tokens (vec (js/Array.from (or (.-tokens parsed) #js [])))
            positionals (vec (js/Array.from (.-positionals parsed)))]
        (loop [idx 0
               seen #{}
               options {}
               repeated {}]
          (if (>= idx (count tokens))
            {:ok true
             :value {:options options
                     :repeated repeated
                     :positionals positionals}}
            (let [tok (nth tokens idx)]
              (if (not= "option" (.-kind tok))
                (recur (inc idx) seen options repeated)
                (let [opt-name (str "--" (.-name tok))
                      kind (get spec opt-name)
                      tok-val (or (.-value tok) "")]
                  (cond
                    (nil? kind)
                    {:ok false :message (str "unknown option " opt-name)}

                    (and (not= kind "repeatable") (contains? seen opt-name))
                    {:ok false :message (str opt-name " is given more than once")}

                    (= kind "flag")
                    (recur (inc idx)
                           (conj seen opt-name)
                           (assoc options opt-name true)
                           repeated)

                    (= kind "repeatable")
                    (recur (inc idx)
                           (conj seen opt-name)
                           options
                           (update repeated opt-name (fnil conj []) tok-val))

                    :else
                    (recur (inc idx)
                           (conj seen opt-name)
                           (assoc options opt-name tok-val)
                           repeated)))))))))))

(def ^:private subcommands
  (array-map
   "query"
   {:help help/query-help
    :spec {"--browser" "value"
           "--pid" "value"
           "--socket" "value"
           "--depth" "value"
           "--include-window-fields" "value"
           "--exclude-window-fields" "value"
           "--include-group-fields" "value"
           "--exclude-group-fields" "value"
           "--include-tab-fields" "value"
           "--exclude-tab-fields" "value"
           "--where" "value"
           "--where-from" "value"
           "--no-prune-empty" "flag"
           "--caller" "value"
           "--reason" "value"
           "--json" "flag"}}

   "apply"
   {:help help/apply-help
    :spec {"--browser" "value"
           "--pid" "value"
           "--socket" "value"
           "--from" "value"
           "--mode" "value"
           "--on-mismatch" "value"
           "--dry-run" "flag"
           "--wait-for-load" "flag"
           "--caller" "value"
           "--reason" "value"
           "--json" "flag"}}

   "status"
   {:help help/status-help
    :spec {"--browser" "value"
           "--pid" "value"
           "--socket" "value"
           "--json" "flag"}}

   "install"
   {:help help/install-help
    :spec {"--dry-run" "flag"}}

   "uninstall"
   {:help help/uninstall-help
    :spec {"--dry-run" "flag"}}

   "which"
   {:help help/which-help
    :spec {"--list" "flag"
           "--urls" "flag"
           "--app" "value"}}

   "wake"
   {:help help/wake-help
    :spec {"--app" "value"
           "--mode" "value"
           "--settle" "value"
           "--never-use" "repeatable"}}

   "focus"
   {:help help/focus-help
    :spec {"--app" "repeatable"}}

   "review-queue"
   {:help help/review-queue-help
    :spec {"--chunk-size" "value"
           "--format" "value"
           "--no-fetch" "flag"
           "--chunk-mode" "value"
           "--group" "value"
           "--sound" "value"
           "--announce-sound" "value"
           "--announce" "flag"
           "--notify" "flag"
           "--browser" "value"
           "--pid" "value"
           "--socket" "value"}}))

(defn- one-of? [allowed value]
  (boolean (some #(= % value) allowed)))

(defn- parse-positive-int [raw]
  (when (some? (re-matches #"[1-9]\d*" raw))
    (let [v (js/Number raw)]
      (when (js/Number.isSafeInteger v)
        v))))

(defn- repeated-option [scanned opt-name]
  (get-in scanned [:repeated opt-name] []))

(defn- string-option [scanned opt-name]
  (let [v (get-in scanned [:options opt-name])]
    (when (string? v) v)))

(defn- flag? [scanned opt-name]
  (true? (get-in scanned [:options opt-name])))

(defn- usage [message subcommand]
  {:kind "usage-error"
   :message message
   :subcommand subcommand})

(defn- asks-for-help? [args]
  (let [v (vec args)
        end-idx (.indexOf (clj->js v) "--")
        prefix (if (neg? end-idx) v (subvec v 0 end-idx))]
    (boolean (some #(or (= % "--help") (= % "-h")) prefix))))

(defn- parse-target [scanned subcommand]
  (let [raw-browser (string-option scanned "--browser")
        raw-pid (string-option scanned "--pid")
        parsed-pid (when (some? raw-pid) (parse-positive-int raw-pid))
        sock (string-option scanned "--socket")]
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
  (let [caller (string-option scanned "--caller")
        reason (string-option scanned "--reason")]
    (when (or (some? caller) (some? reason))
      (cond-> {}
        (some? caller) (assoc "caller" caller)
        (some? reason) (assoc "reason" reason)))))

(defn- parse-csv-fields [raw allowed opt-name]
  (let [items (->> (str/split raw #",")
                   (map str/trim)
                   (remove #(= % ""))
                   vec)]
    (if (empty? items)
      {:ok false
       :error (usage (str opt-name " must list at least one field") "query")}
      (loop [idx 0]
        (if (>= idx (count items))
          {:ok true :value items}
          (let [item (nth items idx)]
            (if (one-of? allowed item)
              (recur (inc idx))
              {:ok false
               :error (usage (str opt-name " contains unknown field " (json/write-json item)
                                  "; allowed: " (str/join ", " allowed))
                             "query")})))))))

(defn- parse-projection [scanned inc-flag exc-flag allowed]
  (let [raw-inc (string-option scanned inc-flag)
        raw-exc (string-option scanned exc-flag)]
    (cond
      (and (some? raw-inc) (some? raw-exc))
      {:ok false
       :error (usage (str inc-flag " and " exc-flag " cannot both be given") "query")}

      (some? raw-inc)
      (let [res (parse-csv-fields raw-inc allowed inc-flag)]
        (if (:ok res)
          {:ok true :value {"include" (:value res)}}
          res))

      (some? raw-exc)
      (let [res (parse-csv-fields raw-exc allowed exc-flag)]
        (if (:ok res)
          {:ok true :value {"exclude" (:value res)}}
          res))

      :else
      {:ok true :value nil})))

(defn- parse-query [scanned target]
  (let [pos (:positionals scanned)
        raw-depth (string-option scanned "--depth")]
    (cond
      (seq pos)
      (usage (str "query takes no arguments, but was given " (json/write-json (first pos))) "query")

      (and (some? raw-depth) (not (one-of? proto/depths raw-depth)))
      (usage (str "--depth must be one of " (str/join ", " proto/depths)
                  ", not " (json/write-json raw-depth))
             "query")

      :else
      (let [win-p (parse-projection scanned "--include-window-fields" "--exclude-window-fields" proto/window-fields)
            grp-p (when (:ok win-p)
                    (parse-projection scanned "--include-group-fields" "--exclude-group-fields" proto/group-fields))
            tab-p (when (and grp-p (:ok grp-p))
                    (parse-projection scanned "--include-tab-fields" "--exclude-tab-fields" proto/tab-fields))]
        (cond
          (not (:ok win-p)) (:error win-p)
          (not (:ok grp-p)) (:error grp-p)
          (not (:ok tab-p)) (:error tab-p)
          :else
          (let [where-inline (string-option scanned "--where")
                where-from (string-option scanned "--where-from")]
            (if (and (some? where-inline) (some? where-from))
              (usage "--where and --where-from cannot both be given" "query")
              (let [fields (when (or (some? (:value win-p))
                                     (some? (:value grp-p))
                                     (some? (:value tab-p)))
                             (cond-> {}
                               (some? (:value win-p)) (assoc "window" (:value win-p))
                               (some? (:value grp-p)) (assoc "group" (:value grp-p))
                               (some? (:value tab-p)) (assoc "tab" (:value tab-p))))
                    where (cond
                            (some? where-inline) {:kind "inline" :text where-inline}
                            (some? where-from) {:kind "file" :path where-from}
                            :else nil)
                    meta-map (parse-meta scanned)]
                {:kind "run"
                 :command (cond-> (merge {:command "query"
                                          :json (flag? scanned "--json")}
                                         target)
                            (some? raw-depth) (assoc :depth raw-depth)
                            (some? fields) (assoc :fields fields)
                            (some? where) (assoc :where where)
                            (flag? scanned "--no-prune-empty") (assoc :prune-empty false)
                            (some? meta-map) (assoc :meta meta-map))}))))))))

(defn- parse-apply [scanned target]
  (let [pos (:positionals scanned)
        from (string-option scanned "--from")
        raw-mode (string-option scanned "--mode")
        raw-mismatch (string-option scanned "--on-mismatch")
        meta-map (parse-meta scanned)]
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
      {:kind "run"
       :command (cond-> (merge {:command "apply"
                                :from from
                                :dry-run (flag? scanned "--dry-run")
                                :wait-for-load (flag? scanned "--wait-for-load")
                                :json (flag? scanned "--json")}
                               target)
                  (some? raw-mode) (assoc :mode raw-mode)
                  (some? raw-mismatch) (assoc :on-mismatch raw-mismatch)
                  (some? meta-map) (assoc :meta meta-map))})))

(defn- parse-status [scanned target]
  (let [pos (:positionals scanned)]
    (if (seq pos)
      (usage (str "status takes no arguments, but was given " (json/write-json (first pos))) "status")
      {:kind "run"
       :command (merge {:command "status"
                        :json (flag? scanned "--json")}
                       target)})))

(defn- parse-setup [cmd-name]
  (fn [scanned]
    (let [pos (:positionals scanned)]
      (if (seq pos)
        (usage (str cmd-name " takes no arguments, but was given " (json/write-json (first pos))) cmd-name)
        {:kind "run"
         :command {:command cmd-name
                   :dry-run (flag? scanned "--dry-run")}}))))

(defn- parse-which [scanned]
  (let [list? (flag? scanned "--list")
        urls? (flag? scanned "--urls")
        app (string-option scanned "--app")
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
        {:kind "run"
         :command {:command "which"
                   :action {:mode "resolve" :app app}}})

      (some? app)
      (usage "--app is only valid with `which resolve`" "which")

      list?
      (if (seq pos)
        (usage (str "which --list takes no arguments, but was given "
                    (json/write-json (first pos)))
               "which")
        {:kind "run"
         :command {:command "which"
                   :action {:mode "list" :urls urls?}}})

      urls?
      (usage "--urls requires --list" "which")

      (or (not= 1 (count pos)) (= "" (first pos)))
      (usage "which needs <marker>, --list, or `resolve --app <app>`" "which")

      :else
      {:kind "run"
       :command {:command "which"
                 :action {:mode "marker" :marker (first pos)}}})))

(defn- parse-wake [scanned]
  (let [pos (:positionals scanned)
        app (string-option scanned "--app")
        raw-mode (or (string-option scanned "--mode") which/default-wake-mode)
        raw-settle (string-option scanned "--settle")
        parsed-settle (if (nil? raw-settle) which/settle-seconds (js/Number raw-settle))]
    (cond
      (seq pos)
      (usage (str "wake takes no arguments, but was given " (json/write-json (first pos))) "wake")

      (or (nil? app) (= app ""))
      (usage "wake needs --app <app>" "wake")

      (not (one-of? which/wake-modes raw-mode))
      (usage (str "--mode must be one of " (str/join ", " which/wake-modes)
                  ", not " (json/write-json raw-mode))
             "wake")

      (and (some? raw-settle)
           (or (str/blank? raw-settle)
               (not (js/Number.isFinite parsed-settle))
               (neg? parsed-settle)))
      (usage (str "--settle must be a non-negative number, not " (json/write-json raw-settle)) "wake")

      :else
      {:kind "run"
       :command {:command "wake"
                 :options {:app app
                           :mode raw-mode
                           :settle parsed-settle
                           :never-use (repeated-option scanned "--never-use")}}})))

(defn- parse-focus [scanned]
  (let [pos (:positionals scanned)]
    (cond
      (or (empty? pos) (= "" (first pos)))
      (usage "focus needs <url-prefix>" "focus")

      (> (count pos) 1)
      (usage (str "focus takes one <url-prefix>, but was given " (json/write-json (second pos))) "focus")

      :else
      {:kind "run"
       :command {:command "focus"
                 :options {:prefix (first pos)
                           :apps (repeated-option scanned "--app")}}})))

(defn- parse-review-queue [scanned target]
  (let [pos (:positionals scanned)
        raw-chunk-size (string-option scanned "--chunk-size")
        parsed-chunk (if (nil? raw-chunk-size)
                       rq/default-chunk-size
                       (parse-positive-int raw-chunk-size))
        raw-format (string-option scanned "--format")
        raw-chunk-mode (or (string-option scanned "--chunk-mode") rq/default-chunk-mode)]
    (cond
      (> (count pos) 1)
      (usage (str "review-queue takes at most one queue file, but was given "
                  (json/write-json (second pos)))
             "review-queue")

      (nil? parsed-chunk)
      (usage (str "--chunk-size must be a positive integer, not "
                  (json/write-json raw-chunk-size))
             "review-queue")

      (and (some? raw-format) (not (one-of? rq-core/queue-formats raw-format)))
      (usage (str "--format must be one of " (str/join ", " rq-core/queue-formats)
                  ", not " (json/write-json raw-format))
             "review-queue")

      (not (one-of? rq-core/chunk-modes raw-chunk-mode))
      (usage (str "--chunk-mode must be one of " (str/join ", " rq-core/chunk-modes)
                  ", not " (json/write-json raw-chunk-mode))
             "review-queue")

      :else
      (let [file (first pos)]
        {:kind "run"
         :command {:command "review-queue"
                   :options (cond-> (merge target
                                           {:chunk-size parsed-chunk
                                            :no-fetch (flag? scanned "--no-fetch")
                                            :chunk-mode raw-chunk-mode
                                            :group (or (string-option scanned "--group") rq/default-group)
                                            :sound (or (string-option scanned "--sound") rq/default-sound)
                                            :announce-sound (or (string-option scanned "--announce-sound")
                                                                rq/default-announce-sound)
                                            :announce (flag? scanned "--announce")
                                            :notify (flag? scanned "--notify")})
                              (some? file) (assoc :file file)
                              (some? raw-format) (assoc :format raw-format))}}))))

(defn- with-target [subcommand parser-fn]
  (fn [scanned]
    (let [target (parse-target scanned subcommand)]
      (if (:ok target)
        (parser-fn scanned (:value target))
        (:error target)))))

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

(defn- format-list [items]
  (let [v (vec items)
        n (count v)]
    (if (<= n 1)
      (or (first v) "")
      (str (str/join ", " (subvec v 0 (dec n))) " or " (peek v)))))

(def ^:private command-names
  (format-list (keys subcommands)))

(defn parse-arguments
  "Purely parses CLI arguments into `:kind` `\"help\"` | `\"version\"` | `\"run\"` | `\"usage-error\"`."
  [args]
  (let [v (vec args)
        first-arg (first v)
        rest-args (if (seq v) (subvec v 1) [])]
    (cond
      (nil? first-arg)
      (usage (str "a command is needed: " command-names) nil)

      (or (= first-arg "--help") (= first-arg "-h"))
      {:kind "help" :text help/main-help}

      (= first-arg "--version")
      (if (empty? rest-args)
        {:kind "version"}
        (usage "--version takes no arguments" nil))

      (contains? subcommands first-arg)
      (let [{:keys [help spec]} (get subcommands first-arg)]
        (if (asks-for-help? rest-args)
          {:kind "help" :text help}
          (let [scanned (scan rest-args spec)]
            (if (:ok scanned)
              ((get subcommand-parsers first-arg) (:value scanned))
              (usage (:message scanned) first-arg)))))

      (option-arg? first-arg)
      (usage (str "unknown option " first-arg) nil)

      :else
      (usage (str "unknown command " (json/write-json first-arg)
                  "; the commands are " command-names)
             nil))))
