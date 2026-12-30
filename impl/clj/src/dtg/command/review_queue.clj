(ns dtg.command.review-queue
  "`review-queue` subcommand edge: parses EDN (`clojure.edn`) or JSON queue
  files, queries `gh` for PR/issue state and stack metadata, reconciles the
  target tab group through protocol `2` `query` and `apply`, and triggers macOS
  sounds/notifications."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [dtg.command.applescript :as as]
            [dtg.command.output :as out]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [dtg.review-queue-core :as rq])
  (:import [java.io PushbackReader StringReader]))

(set! *warn-on-reflection* true)

(def ^:const default-chunk-size 5)
(def ^String default-chunk-mode "current-only")
(def ^String default-group "Review")
(def ^String default-sound
  "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/AlertTones/EncoreInfinitum/Handoff-EncoreInfinitum.caf")
(def ^String default-announce-sound
  "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/AlertTones/EncoreInfinitum/Slide-EncoreInfinitum.caf")

(defn parse-edn
  "Parses strictly one EDN form from `text` via `clojure.edn/read`."
  [^String text]
  (let [rdr (PushbackReader. (StringReader. text))
        val (edn/read {:eof ::eof} rdr)]
    (when (= val ::eof)
      (throw (ex-info "unexpected end of EDN" {})))
    (let [trailing (edn/read {:eof ::eof} rdr)]
      (when (not= trailing ::eof)
        (throw (ex-info "unexpected trailing EDN" {}))))
    val))

(def ^:private keyword-value-keys #{"kind"})

(defn- format-edn-val ^String [value ^long indent as-keyword?]
  (cond
    (nil? value) "nil"
    (or (boolean? value) (number? value)) (str value)
    (keyword? value) (str value)
    (string? value) (if as-keyword? (str ":" value) (json/write-json value))

    (and (sequential? value) (not (map? value)))
    (if (empty? value)
      "[]"
      (let [pad (apply str (repeat (inc indent) \space))
            items (mapv #(format-edn-val % (inc indent) false) value)
            joined (str/join " " items)]
        (if (and (every? #(not (str/includes? % "\n")) items)
                 (< (count joined) 60))
          (str "[" joined "]")
          (str "[" (str/join (str "\n" pad) items) "]"))))

    (map? value)
    (if (empty? value)
      "{}"
      (let [pad (apply str (repeat (inc indent) \space))
            pairs (mapv (fn [[k v]]
                          (let [ks (if (keyword? k)
                                     (if-let [ns-part (namespace k)]
                                       (str ns-part "/" (name k))
                                       (name k))
                                     (str k))
                                child-indent (+ indent (count ks) 3)]
                            (str ":" ks " "
                                 (format-edn-val v child-indent (contains? keyword-value-keys ks)))))
                        value)
            joined (str/join ", " pairs)]
        (if (and (every? #(not (str/includes? % "\n")) pairs)
                 (< (count joined) 60))
          (str "{" joined "}")
          (str "{" (str/join (str ",\n" pad) pairs) "}"))))

    :else
    (json/write-json (str value))))

(defn format-edn
  "Formats data as readable Clojure EDN matching `review-queue` conventions."
  ^String [value]
  (format-edn-val value 0 false))

(defn format-pretty-json
  "Formats Clojure data as 2-space pretty-printed JSON matching `JSON.stringify(v, null, 2)`."
  (^String [v]
   (format-pretty-json v 0))
  (^String [v ^long indent]
   (cond
     (or (nil? v) (boolean? v) (number? v) (string? v))
     (json/write-json v)

     (and (sequential? v) (not (map? v)))
     (if (empty? v)
       "[]"
       (let [inner-pad (apply str (repeat (+ indent 2) \space))
             outer-pad (apply str (repeat indent \space))
             items (map #(str inner-pad (format-pretty-json % (+ indent 2))) v)]
         (str "[\n" (str/join ",\n" items) "\n" outer-pad "]")))

     (map? v)
     (if (empty? v)
       "{}"
       (let [inner-pad (apply str (repeat (+ indent 2) \space))
             outer-pad (apply str (repeat indent \space))
             entries (map (fn [[k val]]
                            (let [ks (if (keyword? k) (name k) (str k))]
                              (str inner-pad (json/write-json ks) ": "
                                   (format-pretty-json val (+ indent 2)))))
                          v)]
         (str "{\n" (str/join ",\n" entries) "\n" outer-pad "}")))

     :else
     (json/write-json (str v)))))

(defn- target-args [options]
  (cond-> []
    (some? (:browser options)) (into ["--browser" (:browser options)])
    (some? (:pid options)) (into ["--pid" (str (:pid options))])
    (some? (:socket options)) (into ["--socket" (:socket options)])))

(defn send-notification [note sound env]
  ((:spawn-process env) ["afplay" sound])
  (if ((:which env) "terminal-notifier")
    (let [argv (cond-> ["terminal-notifier"
                        "-title" (get note "title")
                        "-message" (get note "message")
                        "-group" (get note "group")]
                 (some? (get note "url")) (into ["-open" (get note "url")]))]
      ((:run-process env) argv)
      (let [listed ((:run-process env) ["terminal-notifier" "-list" (get note "group")])]
        {"delivered" (rq/delivered? (get note "group") (or (:stdout listed) ""))}))
    (do
      ((:run-process env)
       ["osascript" "-e"
        (str "display notification " (as/applescript-string (get note "message"))
             " with title " (as/applescript-string (get note "title")))])
      {})))

(defn send-announcement [note sound env]
  (let [outcome (send-notification note sound env)]
    ((:sleep-ms env) 1000)
    outcome))

(defn read-group [title target-flags env]
  (let [where-json (json/write-json {"group" {"===" [{"var" "group.title"} title]}})
        argv (-> ["query"]
                 (into target-flags)
                 (into ["--where" where-json
                        "--caller" "review-queue"
                        "--reason" (str "Read group " title)
                        "--json"]))
        raw ((:run-tab-group env) argv nil)
        interpreted (rq/interpret-tab-group-response
                     {"exit" (:exit raw)
                      "stdout" (:stdout raw)
                      "stderr" (:stderr raw)})]
    (if (contains? interpreted "failure")
      interpreted
      (rq/extract-named-group (get interpreted "tab-group") title))))

(defn set-group [title group-id target-urls target-flags env]
  (let [change (if (some? group-id)
                 (if (empty? target-urls)
                   {"kind" "group" "id" group-id "to" nil}
                   {"kind" "group"
                    "id" group-id
                    "mode" "replace"
                    "to" {"title" title
                          "tabs" (mapv #(hash-map "url" %) target-urls)}})
                 {"kind" "group"
                  "to" {"createWindow" true
                        "title" title
                        "tabs" (mapv #(hash-map "url" %) target-urls)}})
        cnt (count target-urls)
        payload (json/write-json
                 {"protocol" proto/protocol-version
                  "command" "apply"
                  "meta" {"caller" "review-queue"
                          "reason" (str "Reconcile " title " (" cnt " tab"
                                        (if (== cnt 1) "" "s") ")")}
                  "waitForLoad" true
                  "changes" [change]})
        argv (-> ["apply"]
                 (into target-flags)
                 (into ["--from" "-" "--json"]))
        raw ((:run-tab-group env) argv payload)
        interpreted (rq/interpret-tab-group-response
                     {"exit" (:exit raw)
                      "stdout" (:stdout raw)
                      "stderr" (:stderr raw)})]
    (if (contains? interpreted "failure")
      {"failure" (get interpreted "failure")}
      {"tab-group" (get interpreted "tab-group")})))

(defn reconcile [options items env]
  (let [title (:group options)
        t-flags (target-args options)
        t-urls (rq/group-urls items)
        current (read-group title t-flags env)]
    (cond
      (contains? current "failure")
      {"failure" (get current "failure")}

      (not (rq/needs-set (get current "pages") t-urls))
      {"unchanged" true}

      :else
      (let [announce-note (when (:announce options)
                            (rq/announcement title t-urls))
            announced (when (some? announce-note)
                        (merge announce-note
                               (send-announcement announce-note (:announce-sound options) env)))
            set-outcome (set-group title (get current "groupId") t-urls t-flags env)
            ready-note (when (and (:notify options)
                                  (contains? set-outcome "tab-group"))
                         (rq/notification items))
            told (when (some? ready-note)
                   (merge ready-note
                          (send-notification ready-note (:sound options) env)))]
        (cond-> set-outcome
          (some? announced) (assoc "announcement" announced)
          (some? told) (assoc "notification" told))))))

(defn- fetch-item-state [item run-proc]
  (if (true? (get item "done"))
    item
    (if-let [ref (rq/github-ref (get item "url"))]
      (let [res (run-proc ["gh"
                           (if (= "pr" (get ref "type")) "pr" "issue")
                           "view"
                           (get ref "url")
                           "--json" "state"
                           "--jq" ".state"])]
        (if (and (some? res) (zero? (long (:exit res))))
          (assoc item "state" (str/trim (:stdout res)))
          (assoc item "state-error" (str/trim (or (:stderr res) "gh failed")))))
      item)))

(defn- fetch-open-prs [repo run-proc]
  (let [res (run-proc ["gh" "pr" "list"
                       "--repo" repo
                       "--state" "open"
                       "--limit" "500"
                       "--json" "url,baseRefName,headRefName"])]
    (if (or (nil? res) (not (zero? (long (:exit res)))))
      []
      (let [parsed (json/parse-json (:stdout res))
            arr (when (get parsed "ok") (get parsed "value"))]
        (if-not (and (sequential? arr) (not (map? arr)))
          []
          (into []
                (keep (fn [entry]
                        (when (and (map? entry)
                                   (string? (get entry "url"))
                                   (string? (get entry "baseRefName"))
                                   (string? (get entry "headRefName")))
                          {"url" (get entry "url")
                           "base" (get entry "baseRefName")
                           "head" (get entry "headRefName")})))
                arr))))))

(defn run-review-queue [options io]
  (let [fmt (or (:format options)
                (if (and (string? (:file options))
                         (str/ends-with? ^String (:file options) ".json"))
                  "json"
                  "edn"))
        read-res (try
                   {:ok true :text ((:read-queue-text io) (:file options))}
                   (catch Throwable t
                     {:ok false :error (or (.getMessage t) (str (class t)))}))]
    (if-not (:ok read-res)
      {:stdout ""
       :stderr (str "review-queue: cannot read queue: " (:error read-res) "\n")
       :status (:usage out/exit-codes)}
      (let [parse-res (if (= fmt "json")
                        (let [p (json/parse-json (:text read-res))]
                          (if (get p "ok")
                            {:ok true :value (get p "value")}
                            {:ok false :error (get p "error")}))
                        (try
                          {:ok true :value (parse-edn (:text read-res))}
                          (catch Throwable t
                            {:ok false :error (or (.getMessage t) (str (class t)))})))]
        (if-not (:ok parse-res)
          {:stdout ""
           :stderr (str "review-queue: invalid " (str/upper-case fmt) ": " (:error parse-res) "\n")
           :status (:usage out/exit-codes)}
          (let [parsed (:value parse-res)]
            (if-not (and (sequential? parsed) (not (map? parsed)))
              {:stdout ""
               :stderr "review-queue: queue must be a list of items\n"
               :status (:usage out/exit-codes)}
              (let [normalized (rq/normalize parsed)
                    item-problems (rq/problems normalized)]
                (if (seq item-problems)
                  {:stdout ""
                   :stderr (str (str/join "\n" item-problems) "\n")
                   :status (:usage out/exit-codes)}
                  (let [enriched (if (:no-fetch options)
                                   normalized
                                   (let [with-states (mapv #(fetch-item-state % (:run-process io)) normalized)
                                         open-prs (into []
                                                        (mapcat #(fetch-open-prs % (:run-process io)))
                                                        (rq/pr-repos normalized))]
                                     (rq/with-stacks with-states open-prs)))
                        q-plan (rq/plan (:chunk-size options) enriched)
                        reconciled (reconcile options (rq/group-items q-plan (:chunk-mode options)) io)
                        rep (rq/report reconciled)
                        stderr (apply str (map #(str "review-queue: " % "\n") (get rep "warnings")))
                        combined (merge q-plan reconciled)
                        stdout (if (= fmt "json")
                                 (str (format-pretty-json combined) "\n")
                                 (str (format-edn combined) "\n"))]
                    {:stdout stdout
                     :stderr stderr
                     :status (int (get rep "exit"))}))))))))))
