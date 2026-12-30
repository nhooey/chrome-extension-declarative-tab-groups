(ns dtg.command.output
  "Pure protocol `2` request construction, response formatting, and CLI exit
  code derivation (`0`/`1`/`2`/`3`/`4`)."
  (:require [clojure.string :as str]
            [dtg.command.help :as help]
            [dtg.json :as json]
            [dtg.protocol :as proto]))

(set! *warn-on-reflection* true)

(def exit-codes
  {:success 0
   :failure 1
   :usage 2
   :kept 3
   :not-connected 4})

(defn build-raw-request
  "Builds the raw unvalidated protocol `2` request map from parsed `command`
  and optional external JSON text (`--where`, `--where-from`, or `--from`)."
  ([command]
   (build-raw-request command nil))
  ([command payload-text]
   (case (:command command)
     "status"
     (proto/succeed {"protocol" proto/protocol-version
                     "command" "query"
                     "depth" "meta"})

     "query"
     (if (some? payload-text)
       (let [parsed (json/parse-json payload-text)]
         (if-not (get parsed "ok")
           (proto/fail "the --where JSON is not valid JSON")
           (proto/succeed
            (cond-> {"protocol" proto/protocol-version
                     "command" "query"}
              (some? (:meta command)) (assoc "meta" (:meta command))
              (some? (:depth command)) (assoc "depth" (:depth command))
              (some? (:fields command)) (assoc "fields" (:fields command))
              true (assoc "where" (get parsed "value"))
              (contains? command :prune-empty) (assoc "pruneEmpty" (:prune-empty command))))))
       (proto/succeed
        (cond-> {"protocol" proto/protocol-version
                 "command" "query"}
          (some? (:meta command)) (assoc "meta" (:meta command))
          (some? (:depth command)) (assoc "depth" (:depth command))
          (some? (:fields command)) (assoc "fields" (:fields command))
          (contains? command :prune-empty) (assoc "pruneEmpty" (:prune-empty command)))))

     "apply"
     (let [parsed (json/parse-json (or payload-text ""))]
       (cond
         (not (get parsed "ok"))
         (proto/fail "the --from payload is not valid JSON")

         (not (map? (get parsed "value")))
         (proto/fail "the --from payload must be one JSON object")

         :else
         (let [raw (get parsed "value")
               existing-meta (when (map? (get raw "meta")) (get raw "meta"))
               cmd-meta (:meta command)
               merged-meta (when (or (some? existing-meta) (some? cmd-meta))
                             (merge (or existing-meta {}) (or cmd-meta {})))]
           (proto/succeed
            (cond-> (assoc raw
                           "protocol" (if (contains? raw "protocol")
                                        (get raw "protocol")
                                        proto/protocol-version)
                           "command" (if (contains? raw "command")
                                       (get raw "command")
                                       "apply"))
              (some? (:mode command)) (assoc "mode" (:mode command))
              (some? (:on-mismatch command)) (assoc "onMismatch" (:on-mismatch command))
              (:dry-run command) (assoc "dryRun" true)
              (:wait-for-load command) (assoc "waitForLoad" true)
              (some? merged-meta) (assoc "meta" merged-meta)))))))))

(defn exit-status
  "Derives the CLI exit code (`0`, `1`, `3`, `4`) for a validated protocol `2` response."
  ^long [response]
  (if-not (true? (get response "ok"))
    (if (= "not-connected" (get-in response ["error" "code"]))
      (:not-connected exit-codes)
      (:failure exit-codes))
    (if (= "apply" (get response "command"))
      (cond
        (some #(= "unsubmitted-form" (get % "reason")) (get response "skipped"))
        (:kept exit-codes)

        (seq (get response "failed"))
        (:failure exit-codes)

        :else
        (:success exit-codes))
      (:success exit-codes))))

(def ^:private control-char-regex #"[\u0000-\u001f\u007f-\u009f]")

(defn printable
  "Replaces terminal C0/DEL/C1 control characters with U+FFFD."
  ^String [^String text]
  (str/replace text control-char-regex "\uFFFD"))

(defn- trim-end [^String s]
  (str/replace s #"\s+$" ""))

(defn- format-tab-badges [tab]
  (let [badges (cond-> []
                 (true? (get tab "active")) (conj "active")
                 (true? (get tab "discarded")) (conj "discarded")
                 (true? (get tab "frozen")) (conj "frozen")
                 (true? (get tab "pinned")) (conj "pinned")
                 (true? (get tab "audible")) (conj "audible")
                 (true? (get tab "muted")) (conj "muted")
                 (contains? tab "form") (conj (str "form:" (get tab "form"))))]
    (if (empty? badges)
      ""
      (str " [" (str/join ", " badges) "]"))))

(defn- render-tab-line [tab indent]
  (let [id-part (if (contains? tab "id") (str "#" (get tab "id") " ") "")
        url-part (get tab "url" "")
        title (get tab "title")
        title-part (if (and (some? title) (not= title "") (not= title url-part))
                     (str " " (json/write-json title))
                     "")]
    (trim-end (str indent "tab " id-part url-part title-part (format-tab-badges tab)))))

(defn- render-query [response command version]
  (if (or (= "status" (:command command))
          (not (contains? response "windows")))
    [(str help/program " " version)
     (str "extension " (get response "extension"))
     (str (get-in response ["browser" "name"]) " " (get-in response ["browser" "version"]))]
    (let [windows (get response "windows")]
      (if (empty? windows)
        ["(no matching windows)"]
        (into []
              (mapcat
               (fn [win]
                 (let [win-base (str/trim (str "window " (if (contains? win "id")
                                                           (str "#" (get win "id"))
                                                           "")))
                       win-parts (cond-> [win-base]
                                   (true? (get win "focused")) (conj "[focused]")
                                   (contains? win "tabCount") (conj (str "(" (get win "tabCount") " tabs)")))
                       win-header (str/join " " win-parts)
                       item-lines (into []
                                        (mapcat
                                         (fn [item]
                                           (if (or (= "group" (get item "kind"))
                                                   (contains? item "tabs")
                                                   (contains? item "collapsed"))
                                             (let [g-base (trim-end (str "  group "
                                                                         (if (contains? item "id")
                                                                           (str "#" (get item "id"))
                                                                           "")))
                                                   g-parts (->> [g-base
                                                                 (if (contains? item "title")
                                                                   (json/write-json (get item "title"))
                                                                   "")
                                                                 (if (contains? item "color")
                                                                   (str "[" (get item "color")
                                                                        (if (true? (get item "collapsed"))
                                                                          ", collapsed"
                                                                          "")
                                                                        "]")
                                                                   "")
                                                                 (if (contains? item "tabCount")
                                                                   (str "(" (get item "tabCount") " tabs)")
                                                                   "")]
                                                                (remove #(= % "")))
                                                   g-header (str/join " " g-parts)
                                                   t-lines (mapv #(render-tab-line % "    ")
                                                                 (get item "tabs" []))]
                                               (into [g-header] t-lines))
                                             [(render-tab-line item "  ")])))
                                        (get win "items" []))]
                   (into [win-header] item-lines))))
              windows)))))

(defn- render-apply [response]
  (let [applied (get response "applied" [])
        unchanged (get response "unchanged" [])
        skipped (get response "skipped" [])
        failed (get response "failed" [])
        loading (long (get response "loading" 0))
        summary (str (if (true? (get response "dryRun")) "dry-run" "apply")
                     ": applied " (count applied)
                     ", unchanged " (count unchanged)
                     ", skipped " (count skipped)
                     ", failed " (count failed)
                     (if (pos? loading) (str ", loading " loading) ""))]
    (-> [summary]
        (into (map (fn [item]
                     (str "  applied [" (get item "index") "] " (get item "kind")
                          (if (contains? item "id") (str " #" (get item "id")) "")
                          (if (contains? item "newId") (str " → #" (get item "newId")) "")
                          (if (contains? item "detail") (str ": " (get item "detail")) "")))
                   applied))
        (into (map (fn [item]
                     (str "  skipped [" (get item "index") "] " (get item "kind")
                          (if (contains? item "id") (str " #" (get item "id")) "")
                          " (" (get item "reason") "): " (get item "message")))
                   skipped))
        (into (map (fn [item]
                     (str "  failed [" (get item "index") "] " (get item "kind")
                          (if (contains? item "id") (str " #" (get item "id")) "")
                          " (" (get item "code") "): " (get item "message")))
                   failed)))))

(defn render-success
  "Formats human-readable lines for a successful `query`, `status`, or `apply` response."
  [response command version]
  (if (= "query" (get response "command"))
    (render-query response command version)
    (render-apply response)))

(defn render-failure
  "Formats stderr text for a protocol `2` Failure response."
  ^String [response]
  (let [err (get response "error")
        header (str help/program ": " (get err "code") ": " (printable (get err "message" "")) "\n")
        mismatches (get err "mismatches" [])]
    (if (empty? mismatches)
      header
      (str header
           (apply str
                  (map (fn [m]
                         (str "  " (get m "scope") "[" (get m "index") "]"
                              (if (contains? m "kind") (str " " (get m "kind")) "")
                              (if (contains? m "id") (str " #" (get m "id")) "")
                              " (" (get m "reason") "): " (printable (get m "message" "")) "\n"))
                       mismatches))))))

(defn- format-lines [xs]
  (apply str (map #(str (printable %) "\n") xs)))

(defn output
  "Turns a command + socket `outcome` into `{:stdout :stderr :status}`."
  [command outcome version]
  (let [parsed (case (:kind outcome)
                 :line (proto/parse-response (:line outcome))
                 :ambiguous-browser (proto/succeed (proto/failure "ambiguous-browser" (:message outcome)))
                 :not-connected (proto/succeed (proto/failure "not-connected" (:message outcome))))
        response (if (get parsed "ok") (get parsed "value") (get parsed "error"))
        json-line (if (= :line (:kind outcome))
                    (str (:line outcome) "\n")
                    (proto/encode response))
        ok? (true? (get response "ok"))]
    {:stdout (cond
               (:json command) json-line
               ok? (format-lines (render-success response command version))
               :else "")
     :stderr (if ok? "" (render-failure response))
     :status (exit-status response)}))
