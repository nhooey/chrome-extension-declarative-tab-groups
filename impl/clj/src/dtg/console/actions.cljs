(ns dtg.console.actions
  "Pure command transformations for the Replicant console UI: dry-run derivation,
  POSIX shell CLI rendering via `shell-quote`, JSONL export, starter templates,
  closed-tab recovery requests, and Live Tree snippet generation."
  (:require ["shell-quote" :as sq]
            [clojure.string :as str]
            [dtg.json :as json]
            [dtg.protocol :as proto]
            [goog.object :as gobj]))

(def ^:private shell-quote-fn
  (or (gobj/get sq "quote")
      (some-> (gobj/get sq "default") (gobj/get "quote"))))

(def ^:private control-chars-re
  #"[\u0000-\u001f\u007f-\u009f]")

(defn- scrub-control-chars [text]
  (str/replace (str text) control-chars-re " "))

(defn shell-quote-args
  "Safely quotes an argument sequence for POSIX shells via `shell-quote`."
  [args]
  (shell-quote-fn (into-array (map scrub-control-chars args))))

(defn to-dry-run
  "Converts an `apply` request into a non-mutating `dryRun: true` copy, or `nil` for `query`."
  [request]
  (when (= "apply" (get request "command"))
    (assoc request "dryRun" true)))

(defn- field-flag-args [flag-prefix spec]
  (if (nil? spec)
    []
    (cond-> []
      (contains? spec "include")
      (into [(str "--include-" flag-prefix "-fields")
             (str/join "," (get spec "include"))])

      (contains? spec "exclude")
      (into [(str "--exclude-" flag-prefix "-fields")
             (str/join "," (get spec "exclude"))]))))

(defn- query-cli-command [request]
  (let [fields (get request "fields")
        meta-map (get request "meta")
        args (cond-> ["declarative-tab-groups" "query"]
               (contains? request "depth")
               (into ["--depth" (get request "depth")])

               true
               (into (field-flag-args "window" (get fields "window")))

               true
               (into (field-flag-args "group" (get fields "group")))

               true
               (into (field-flag-args "tab" (get fields "tab")))

               (contains? request "where")
               (into ["--where" (json/write-json (get request "where"))])

               (false? (get request "pruneEmpty"))
               (conj "--no-prune-empty")

               (contains? meta-map "caller")
               (into ["--caller" (get meta-map "caller")])

               (contains? meta-map "reason")
               (into ["--reason" (get meta-map "reason")])

               true
               (conj "--json"))]
    (shell-quote-args args)))

(defn- escape-control-char [match]
  (let [hex (.toString (.charCodeAt ^js match 0) 16)
        padded (.padStart ^js hex 4 "0")]
    (str "\\u" padded)))

(defn- apply-cli-command [request]
  (let [escaped (str/replace (json/write-json request)
                             control-chars-re
                             escape-control-char)]
    (str (shell-quote-args ["printf" "%s\\n" escaped])
         " | declarative-tab-groups apply --from - --json")))

(defn to-cli-command
  "Renders any protocol 2 request as an equivalent copy-pasteable shell command."
  [request]
  (if (= "query" (get request "command"))
    (query-cli-command request)
    (apply-cli-command request)))

(defn to-jsonl
  "Serializes history entries as newline-delimited JSON (JSONL)."
  [entries]
  (if (empty? entries)
    ""
    (str (str/join "\n" (map json/write-json entries)) "\n")))

(defn reopen-tab-request
  "Builds an `apply` request that reopens a closed tab URL."
  ([url] (reopen-tab-request url nil))
  ([url title]
   (let [label (if (and (string? title) (not= "" title) (not= title url))
                 title
                 url)]
     {"protocol" proto/protocol-version
      "command" "apply"
      "meta" {"caller" "console"
              "reason" (str "Reopen " label)}
      "changes" [{"kind" "tab"
                  "to" {"url" url}}]})))

(def starter-templates
  [{:id "full-tree"
    :label "Full tree"
    :request {"protocol" proto/protocol-version
              "command" "query"
              "depth" "tabs"}}
   {:id "idle-tabs"
    :label "Idle non-discarded tabs"
    :request {"protocol" proto/protocol-version
              "command" "query"
              "depth" "tabs"
              "fields" {"tab" {"include" ["id"
                                          "url"
                                          "title"
                                          "active"
                                          "discarded"
                                          "lastAccessed"]}}
              "where" {"tab" [{"and" [{"!" {"var" "tab.active"}}
                                      {"!" {"var" "tab.discarded"}}]}]}}}
   {:id "dry-run-discard"
    :label "Dry-run discard"
    :request {"protocol" proto/protocol-version
              "command" "apply"
              "dryRun" true
              "meta" {"caller" "console"
                      "reason" "Preview discarding a background tab"}
              "changes" [{"kind" "tab"
                          "id" 1
                          "when" [{"and" [{"!" {"var" "tab.active"}}
                                          {"!" {"var" "tab.discarded"}}]}]
                          "to" {"discarded" true}}]}}
   {:id "meta-status"
    :label "Meta status"
    :request {"protocol" proto/protocol-version
              "command" "query"
              "depth" "meta"}}])

(defn format-pretty-request
  "Formats a request map as 2-space indented JSON."
  [request]
  (js/JSON.stringify (clj->js request) nil 2))

(defn snippet-for-node
  "Builds a ready-to-edit protocol 2 snippet for a clicked Live Tree node."
  [{:keys [kind action node]}]
  (case kind
    "window"
    (let [raw-id (get node "id")
          checked (proto/to-window-id raw-id)]
      (when (get checked "ok")
        (let [wid (get checked "value")]
          (case action
            "query"
            {"protocol" proto/protocol-version
             "command" "query"
             "depth" "tabs"
             "where" {"window" [{"===" [{"var" "window.id"} wid]}]}}

            "open-tab"
            {"protocol" proto/protocol-version
             "command" "apply"
             "dryRun" true
             "meta" {"caller" "console"
                     "reason" (str "Open tab in window " wid)}
             "changes" [{"kind" "tab"
                         "to" {"windowId" wid
                               "url" "https://example.com/"}}]}

            {"protocol" proto/protocol-version
             "command" "apply"
             "dryRun" true
             "meta" {"caller" "console"
                     "reason" (str "Close window " wid)}
             "changes" [{"kind" "window"
                         "id" wid
                         "to" nil}]}))))

    "group"
    (let [raw-id (get node "id")
          checked (proto/to-group-id raw-id)]
      (when (get checked "ok")
        (let [gid (get checked "value")
              label (or (get node "title") (str "#" gid))]
          (case action
            "query"
            {"protocol" proto/protocol-version
             "command" "query"
             "depth" "tabs"
             "where" {"group" [{"===" [{"var" "group.id"} gid]}]}}

            "toggle-collapse"
            (let [next-collapsed (not (true? (get node "collapsed")))]
              {"protocol" proto/protocol-version
               "command" "apply"
               "dryRun" true
               "meta" {"caller" "console"
                       "reason" (str (if next-collapsed "Collapse" "Expand")
                                     " group " label)}
               "changes" [{"kind" "group"
                           "id" gid
                           "to" {"collapsed" next-collapsed}}]})

            {"protocol" proto/protocol-version
             "command" "apply"
             "dryRun" true
             "meta" {"caller" "console"
                     "reason" (str "Close group " label)}
             "changes" [{"kind" "group"
                         "id" gid
                         "to" nil}]}))))

    "tab"
    (let [raw-id (get node "id")
          checked (proto/to-tab-id raw-id)]
      (when (get checked "ok")
        (let [tid (get checked "value")]
          (case action
            "query"
            {"protocol" proto/protocol-version
             "command" "query"
             "depth" "tabs"
             "where" {"tab" [{"===" [{"var" "tab.id"} tid]}]}}

            "discard"
            {"protocol" proto/protocol-version
             "command" "apply"
             "dryRun" true
             "meta" {"caller" "console"
                     "reason" (str "Discard tab " tid)}
             "changes" [{"kind" "tab"
                         "id" tid
                         "when" [{"and" [{"!" {"var" "tab.active"}}
                                         {"!" {"var" "tab.discarded"}}]}]
                         "to" {"discarded" true}}]}

            "ungroup"
            {"protocol" proto/protocol-version
             "command" "apply"
             "dryRun" true
             "meta" {"caller" "console"
                     "reason" (str "Ungroup tab " tid)}
             "changes" [{"kind" "tab"
                         "id" tid
                         "to" {"groupId" nil}}]}

            {"protocol" proto/protocol-version
             "command" "apply"
             "dryRun" true
             "meta" {"caller" "console"
                     "reason" (str "Close tab " tid)}
             "changes" [{"kind" "tab"
                         "id" tid
                         "to" nil}]}))))

    nil))
