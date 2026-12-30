(ns dtg.history
  "Pure command-history ring buffer and human-readable execution summaries
  stored in chrome.storage.local for the toolbar command console."
  (:require [clojure.string :as str]
            [dtg.json :as json]))

(def history-storage-key "history")
(def max-history-entries 200)
(def max-response-preview-bytes 16384)

(defn- plural [cnt one many]
  (str cnt " " (if (= 1 cnt) one many)))

(defn- count-query-tree [response]
  (let [windows (or (get response "windows") [])
        groups (reduce
                (fn [sum win]
                  (+ sum
                     (if (contains? win "items")
                       (count (filter #(= "group" (get % "kind")) (get win "items")))
                       (or (get win "groupCount") 0))))
                0
                windows)
        tabs (reduce
              (fn [sum win]
                (+ sum
                   (if (contains? win "items")
                     (reduce
                      (fn [isum item]
                        (+ isum
                           (if (= "group" (get item "kind"))
                             (if (contains? item "tabs")
                               (count (get item "tabs"))
                               (or (get item "tabCount") 0))
                             1)))
                      0
                      (get win "items"))
                     (or (get win "tabCount") 0))))
              0
              windows)]
    {"windows" (count windows)
     "groups" groups
     "tabs" tabs}))

(defn summarize-query
  "Summarizes a `query` response for the human console activity feed."
  [request response]
  (if-not (true? (get response "ok"))
    {"headline" (str "query failed ("
                     (get-in response ["error" "code"])
                     "): "
                     (get-in response ["error" "message"]))
     "status" "error"
     "counts" {}
     "affectedTabs" []}
    (let [depth (get request "depth" "tabs")]
      (if (= depth "meta")
        {"headline" (str "query (meta) · "
                         (get-in response ["browser" "name"])
                         " "
                         (get-in response ["browser" "version"]))
         "status" "ok"
         "counts" {}
         "affectedTabs" []}
        (let [counts (count-query-tree response)]
          {"headline" (str "query (" depth ") · "
                           (plural (get counts "windows") "window" "windows") ", "
                           (plural (get counts "groups") "group" "groups") ", "
                           (plural (get counts "tabs") "tab" "tabs"))
           "status" "ok"
           "counts" counts
           "affectedTabs" []})))))

(defn summarize-apply
  "Summarizes an `apply` response along with human-resolved tab diffs."
  [request response affected-tabs]
  (let [tabs (vec (or affected-tabs []))]
    (cond
      (not (true? (get response "ok")))
      (let [code (get-in response ["error" "code"])
            msg (get-in response ["error" "message"])
            status (if (= code "precondition-failed") "aborted" "error")]
        {"headline" (if (= status "aborted")
                      (str "apply aborted · " msg)
                      (str "apply failed (" code "): " msg))
         "status" status
         "counts" {}
         "affectedTabs" tabs})

      (not= "apply" (get response "command"))
      {"headline" "unexpected response command"
       "status" "error"
       "counts" {}
       "affectedTabs" tabs}

      :else
      (let [applied-cnt (count (get response "applied"))
            unchanged-cnt (count (get response "unchanged"))
            skipped-cnt (count (get response "skipped"))
            failed-cnt (count (get response "failed"))
            dry-run? (true? (get response "dryRun"))
            counts {"applied" applied-cnt
                    "unchanged" unchanged-cnt
                    "skipped" skipped-cnt
                    "failed" failed-cnt}
            parts (cond-> []
                    (pos? applied-cnt)
                    (conj (str (if dry-run? "would apply " "applied ") applied-cnt))

                    (pos? unchanged-cnt)
                    (conj (str unchanged-cnt " unchanged"))

                    (pos? skipped-cnt)
                    (conj (str skipped-cnt " skipped"))

                    (pos? failed-cnt)
                    (conj (str failed-cnt " failed")))
            prefix (if (true? (get request "dryRun")) "apply (dry-run)" "apply")
            detail (if (empty? parts) "no changes" (str/join ", " parts))]
        {"headline" (str prefix " · " detail)
         "status" (cond
                    (pos? failed-cnt) "error"
                    dry-run? "dry-run"
                    :else "ok")
         "counts" counts
         "affectedTabs" tabs}))))

(defn truncate-response
  "Bounds a stored response preview so chrome.storage.local never bloats."
  [response]
  (let [serialized (json/write-json response)]
    (if (<= (count serialized) max-response-preview-bytes)
      {"preview" response "truncated" false}
      (if (and (true? (get response "ok"))
               (= "query" (get response "command")))
        (let [counts (count-query-tree response)]
          {"preview" (merge {"protocol" (get response "protocol")
                             "ok" true
                             "command" "query"
                             "capturedAt" (get response "capturedAt")
                             "extension" (get response "extension")
                             "browser" (get response "browser")
                             "truncated" true}
                            counts)
           "truncated" true})
        {"preview" {"truncated" true
                    "bytes" (count serialized)
                    "ok" (get response "ok")}
         "truncated" true}))))

(defn create-history-entry
  "Creates a HistoryEntry purely from execution inputs."
  [{:strs [id at durationMs source request response summary]}]
  (let [{:strs [preview truncated]} (truncate-response response)]
    {"id" id
     "at" at
     "durationMs" (max 0 durationMs)
     "source" source
     "request" request
     "responsePreview" preview
     "responseTruncated" truncated
     "summary" summary}))

(defn append-history
  "Prepends `entry` and caps the history ring buffer at `max-entries`."
  ([existing entry] (append-history existing entry max-history-entries))
  ([existing entry max-entries]
   (let [cap (max 0 (js/Math.trunc (or max-entries max-history-entries)))]
     (vec (take cap (cons entry existing))))))

(defn parse-stored-history
  "Safely extracts valid stored history entries from chrome.storage.local."
  [raw]
  (if-not (and (sequential? raw) (not (map? raw)))
    []
    (filterv (fn [item]
               (and (map? item)
                    (string? (get item "id"))
                    (number? (get item "at"))
                    (map? (get item "request"))
                    (map? (get item "summary"))))
             raw)))
