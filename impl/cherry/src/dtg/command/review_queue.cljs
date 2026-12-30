(ns dtg.command.review-queue
  "`review-queue` edge: reads EDN/JSON queue, optionally enriches PR/issue
  states and open stacks via `gh`, reconciles the named tab group via
  protocol 2 `query` and `apply`, and triggers macOS notifications."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require [clojure.string :as str]
            [dtg.command.applescript :as as]
            [dtg.command.edn :as edn]
            [dtg.command.output :as out]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [dtg.review-queue-core :as core]))

(def default-chunk-size 5)
(def default-chunk-mode "current-only")
(def default-group "Review")
(def default-sound
  "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/AlertTones/EncoreInfinitum/Handoff-EncoreInfinitum.caf")
(def default-announce-sound
  "/System/Library/PrivateFrameworks/ToneLibrary.framework/Versions/A/Resources/AlertTones/EncoreInfinitum/Slide-EncoreInfinitum.caf")

(defn- target-args [options]
  (cond-> []
    (some? (:browser options)) (into ["--browser" (:browser options)])
    (some? (:pid options)) (into ["--pid" (str (:pid options))])
    (some? (:socket options)) (into ["--socket" (:socket options)])))

(defn ^:async send-notification [note sound env]
  ((:spawn-process env) ["afplay" sound])
  (if (js-await ((:which env) "terminal-notifier"))
    (let [u (get note "url")
          argv (cond-> ["terminal-notifier"
                        "-title" (get note "title")
                        "-message" (get note "message")
                        "-group" (get note "group")]
                 (some? u) (into ["-open" u]))
          _ (js-await ((:run-process env) argv))
          listed (js-await ((:run-process env) ["terminal-notifier" "-list" (get note "group")]))]
      {"delivered" (core/delivered? (get note "group") (or (get listed "stdout") ""))})
    (do
      (js-await ((:run-process env)
                 ["osascript"
                  "-e"
                  (str "display notification "
                       (as/applescript-string (get note "message"))
                       " with title "
                       (as/applescript-string (get note "title")))]))
      {})))

(defn ^:async send-announcement [note sound env]
  (let [outcome (js-await (send-notification note sound env))]
    (js-await ((:sleep-ms env) 1000))
    outcome))

(defn ^:async read-group [title target-flags env]
  (let [where-str (json/write-json {"group" {"===" [{"var" "group.title"} title]}})
        argv (-> ["query"]
                 (into target-flags)
                 (into ["--where" where-str
                        "--caller" "review-queue"
                        "--reason" (str "Read group " title)
                        "--json"]))
        raw (js-await ((:run-tab-group env) argv nil))
        interpreted (core/interpret-tab-group-response raw)]
    (if (contains? interpreted "failure")
      interpreted
      (core/extract-named-group (get interpreted "tab-group") title))))

(defn ^:async set-group [title group-id target-urls target-flags env]
  (let [tabs-vec (mapv (fn [u] {"url" u}) target-urls)
        change (if (some? group-id)
                 (if (empty? target-urls)
                   {"kind" "group" "id" group-id "to" nil}
                   {"kind" "group"
                    "id" group-id
                    "mode" "replace"
                    "to" {"title" title "tabs" tabs-vec}})
                 {"kind" "group"
                  "to" {"createWindow" true
                        "title" title
                        "tabs" tabs-vec}})
        cnt (count target-urls)
        payload (json/write-json
                 {"protocol" proto/protocol-version
                  "command" "apply"
                  "meta" {"caller" "review-queue"
                          "reason" (str "Reconcile " title " (" cnt " tab" (if (= 1 cnt) "" "s") ")")}
                  "waitForLoad" true
                  "changes" [change]})
        argv (-> ["apply"]
                 (into target-flags)
                 (into ["--from" "-" "--json"]))
        raw (js-await ((:run-tab-group env) argv payload))
        interpreted (core/interpret-tab-group-response raw)]
    (if (contains? interpreted "failure")
      {"failure" (get interpreted "failure")}
      {"tab-group" (get interpreted "tab-group")})))

(defn ^:async reconcile [options items env]
  (let [title (:group options)
        tflags (target-args options)
        turls (core/group-urls items)
        current (js-await (read-group title tflags env))]
    (cond
      (contains? current "failure")
      {"failure" (get current "failure")}

      (not (core/needs-set (get current "pages") turls))
      {"unchanged" true}

      :else
      (let [ann-note (when (true? (:announce options))
                       (core/announcement title turls))
            announced (when (some? ann-note)
                        (merge ann-note
                               (js-await (send-announcement ann-note (:announce-sound options) env))))
            set-outcome (js-await (set-group title (get current "groupId") turls tflags env))
            ready-note (when (and (true? (:notify options))
                                  (contains? set-outcome "tab-group"))
                         (core/notification items))
            told (when (some? ready-note)
                   (merge ready-note
                          (js-await (send-notification ready-note (:sound options) env))))]
        (cond-> set-outcome
          (some? announced) (assoc "announcement" announced)
          (some? told) (assoc "notification" told))))))

(defn- ^:async fetch-item-state [item run-proc]
  (if (true? (get item "done"))
    item
    (if-let [ref (core/github-ref (get item "url"))]
      (let [sub (if (= "pr" (get ref "type")) "pr" "issue")
            res (js-await (run-proc ["gh" sub "view" (get ref "url") "--json" "state" "--jq" ".state"]))]
        (if (and (some? res) (= 0 (get res "exit")))
          (assoc item "state" (str/trim (get res "stdout")))
          (assoc item "state-error" (str/trim (or (get res "stderr") "gh failed")))))
      item)))

(defn- ^:async fetch-open-prs [repo run-proc]
  (let [res (js-await (run-proc ["gh" "pr" "list"
                                 "--repo" repo
                                 "--state" "open"
                                 "--limit" "500"
                                 "--json" "url,baseRefName,headRefName"]))]
    (if (or (nil? res) (not= 0 (get res "exit")))
      []
      (let [parsed (json/parse-json (get res "stdout"))]
        (if-not (and (get parsed "ok") (sequential? (get parsed "value")))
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
                (get parsed "value")))))))

(def ^:private queue-codecs
  {"json" {:parse (fn [text]
                    (let [res (json/parse-json text)]
                      (if (get res "ok")
                        (get res "value")
                        (throw (ex-info (get res "error") {})))))
           :render (fn [data]
                     (str (js/JSON.stringify (clj->js data) nil 2) "\n"))}
   "edn" {:parse edn/parse-edn
          :render (fn [data]
                    (str (edn/format-edn data) "\n"))}})

(defn ^:async run-review-queue [options io]
  (let [file (:file options)
        fmt (or (:format options)
                (if (and (string? file) (str/ends-with? file ".json"))
                  "json"
                  "edn"))
        codec (get queue-codecs fmt)
        read-res (try
                   {:ok true :text (js-await ((:read-queue-text io) file))}
                   (catch :default err
                     {:ok false :message (or (ex-message err) (str err))}))]
    (if-not (:ok read-res)
      {:stdout ""
       :stderr (str "review-queue: cannot read queue: " (:message read-res) "\n")
       :status (:usage out/exit-codes)}
      (let [parse-res (try
                        {:ok true :value ((:parse codec) (:text read-res))}
                        (catch :default err
                          {:ok false :message (or (ex-message err) (str err))}))]
        (if-not (:ok parse-res)
          {:stdout ""
           :stderr (str "review-queue: invalid " (str/upper-case fmt) ": " (:message parse-res) "\n")
           :status (:usage out/exit-codes)}
          (let [parsed (:value parse-res)]
            (if-not (and (sequential? parsed) (not (map? parsed)))
              {:stdout ""
               :stderr "review-queue: queue must be a list of items\n"
               :status (:usage out/exit-codes)}
              (let [normalized (core/normalize parsed)
                    item-problems (core/problems normalized)]
                (if (seq item-problems)
                  {:stdout ""
                   :stderr (str (str/join "\n" item-problems) "\n")
                   :status (:usage out/exit-codes)}
                  (let [enriched
                        (if (true? (:no-fetch options))
                          normalized
                          (let [with-states (loop [idx 0
                                                   acc []]
                                              (if (>= idx (count normalized))
                                                acc
                                                (recur (inc idx)
                                                       (conj acc (js-await (fetch-item-state (nth normalized idx)
                                                                                             (:run-process io)))))))
                                repos (core/pr-repos normalized)
                                open-prs (loop [idx 0
                                                acc []]
                                           (if (>= idx (count repos))
                                             acc
                                             (recur (inc idx)
                                                    (into acc (js-await (fetch-open-prs (nth repos idx)
                                                                                        (:run-process io)))))))]
                            (core/with-stacks with-states open-prs)))
                        qplan (core/plan (:chunk-size options) enriched)
                        result (js-await (reconcile options
                                                    (core/group-items qplan (:chunk-mode options))
                                                    io))
                        rep (core/report result)
                        stderr (apply str (map #(str "review-queue: " % "\n") (get rep "warnings")))
                        stdout ((:render codec) (merge qplan result))]
                    {:stdout stdout
                     :stderr stderr
                     :status (get rep "exit")}))))))))))
