(ns dtg.command.output
  "Pure protocol 2 request builder, exit-code mapping, and human/JSON response renderer."
  (:require [clojure.string :as str]
            [dtg.command.help :as help]
            [dtg.json :as json]
            [dtg.protocol :as proto]))

(def exit-codes
  {:success 0
   :failure 1
   :usage 2
   :kept 3
   :not-connected 4})

(defn build-raw-request
  "Builds an unvalidated protocol 2 request object from a parsed RequestCommand
  and optional external JSON payload text."
  [cmd payload-text]
  (let [cmd-name (:command cmd)]
    (cond
      (= cmd-name "status")
      {"ok" true
       "value" {"protocol" proto/protocol-version
                "command" "query"
                "depth" "meta"}}

      (= cmd-name "query")
      (let [where-res (when (some? payload-text)
                        (json/parse-json payload-text))]
        (if (and (some? where-res) (not (get where-res "ok")))
          {"ok" false "error" "the --where JSON is not valid JSON"}
          {"ok" true
           "value" (cond-> {"protocol" proto/protocol-version
                            "command" "query"}
                     (some? (:meta cmd)) (assoc "meta" (:meta cmd))
                     (some? (:depth cmd)) (assoc "depth" (:depth cmd))
                     (some? (:fields cmd)) (assoc "fields" (:fields cmd))
                     (some? where-res) (assoc "where" (get where-res "value"))
                     (contains? cmd :prune-empty) (assoc "pruneEmpty" (:prune-empty cmd)))}))

      :else
      (let [parsed (json/parse-json (or payload-text ""))]
        (if-not (get parsed "ok")
          {"ok" false "error" "the --from payload is not valid JSON"}
          (let [raw (get parsed "value")]
            (if-not (map? raw)
              {"ok" false "error" "the --from payload must be one JSON object"}
              (let [existing-meta (when (map? (get raw "meta")) (get raw "meta"))
                    cmd-meta (:meta cmd)
                    merged-meta (when (or (some? existing-meta) (some? cmd-meta))
                                  (merge (or existing-meta {}) (or cmd-meta {})))]
                {"ok" true
                 "value" (cond-> (assoc raw
                                        "protocol" (if (some? (get raw "protocol"))
                                                     (get raw "protocol")
                                                     proto/protocol-version)
                                        "command" (if (some? (get raw "command"))
                                                    (get raw "command")
                                                    "apply"))
                           (some? (:mode cmd)) (assoc "mode" (:mode cmd))
                           (some? (:on-mismatch cmd)) (assoc "onMismatch" (:on-mismatch cmd))
                           (true? (:dry-run cmd)) (assoc "dryRun" true)
                           (true? (:wait-for-load cmd)) (assoc "waitForLoad" true)
                           (some? merged-meta) (assoc "meta" merged-meta))}))))))))

(defn exit-status
  "Exit code for a protocol 2 response."
  [response]
  (cond
    (not (true? (get response "ok")))
    (if (= "not-connected" (get-in response ["error" "code"]))
      (:not-connected exit-codes)
      (:failure exit-codes))

    (and (= "apply" (get response "command"))
         (boolean (some #(= "unsubmitted-form" (get % "reason"))
                        (get response "skipped"))))
    (:kept exit-codes)

    (and (= "apply" (get response "command"))
         (seq (get response "failed")))
    (:failure exit-codes)

    :else
    (:success exit-codes)))

(defn printable
  "Replaces C0, DEL, and C1 terminal control characters with U+FFFD."
  [text]
  (let [n (count text)]
    (loop [i 0
           acc []]
      (if (>= i n)
        (apply str acc)
        (let [ch (.charAt text i)
              code (.charCodeAt text i)]
          (recur (inc i)
                 (conj acc (if (or (<= code 0x1f) (<= 0x7f code 0x9f))
                             "\uFFFD"
                             ch))))))))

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
        url-part (or (get tab "url") "")
        title (get tab "title")
        title-part (if (and (string? title) (not= title "") (not= title url-part))
                     (str " " (json/write-json title))
                     "")]
    (str/trimr (str indent "tab " id-part url-part title-part (format-tab-badges tab)))))

(defn- render-query [response cmd version]
  (if (or (= "status" (:command cmd))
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
                 (let [win-header (str/join
                                   " "
                                   (cond-> [(str/trim (str "window "
                                                           (if (contains? win "id")
                                                             (str "#" (get win "id"))
                                                             "")))]
                                     (true? (get win "focused")) (conj "[focused]")
                                     (contains? win "tabCount") (conj (str "(" (get win "tabCount") " tabs)"))))
                       item-lines (into []
                                        (mapcat
                                         (fn [item]
                                           (if (or (= "group" (get item "kind"))
                                                   (contains? item "tabs")
                                                   (contains? item "collapsed"))
                                             (let [grp-parts [(str/trimr (str "  group "
                                                                              (if (contains? item "id")
                                                                                (str "#" (get item "id"))
                                                                                "")))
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
                                                   grp-header (str/join " " (remove #(= "" %) grp-parts))
                                                   tab-lines (mapv #(render-tab-line % "    ")
                                                                   (or (get item "tabs") []))]
                                               (into [grp-header] tab-lines))
                                             [(render-tab-line item "  ")])))
                                        (or (get win "items") []))]
                   (into [win-header] item-lines))))
              windows)))))

(defn- render-apply [response]
  (let [applied (get response "applied")
        unchanged (get response "unchanged")
        skipped (get response "skipped")
        failed (get response "failed")
        loading (get response "loading")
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
                          (if (contains? item "detail") (str ": " (get item "detail")) ""))))
              applied)
        (into (map (fn [item]
                     (str "  skipped [" (get item "index") "] " (get item "kind")
                          (if (contains? item "id") (str " #" (get item "id")) "")
                          " (" (get item "reason") "): " (get item "message"))))
              skipped)
        (into (map (fn [item]
                     (str "  failed [" (get item "index") "] " (get item "kind")
                          (if (contains? item "id") (str " #" (get item "id")) "")
                          " (" (get item "code") "): " (get item "message"))))
              failed))))

(defn render-success [response cmd version]
  (if (= "query" (get response "command"))
    (render-query response cmd version)
    (render-apply response)))

(defn render-failure [response]
  (let [err (get response "error")
        header (str help/program ": " (get err "code") ": " (printable (get err "message")) "\n")
        mismatches (or (get err "mismatches") [])]
    (if (empty? mismatches)
      header
      (str header
           (apply str
                  (map (fn [m]
                         (str "  " (get m "scope") "[" (get m "index") "]"
                              (if (contains? m "kind") (str " " (get m "kind")) "")
                              (if (contains? m "id") (str " #" (get m "id")) "")
                              " (" (get m "reason") "): " (printable (get m "message")) "\n"))
                       mismatches))))))

(defn- format-lines [line-vec]
  (apply str (map #(str (printable %) "\n") line-vec)))

(defn output
  "Produces `{:stdout :stderr :status}` for a RequestCommand and Outcome."
  [cmd outcome version]
  (let [oc-kind (:kind outcome)
        parsed (case oc-kind
                 "line" (proto/parse-response (:line outcome))
                 "ambiguous-browser" {"ok" true
                                      "value" (proto/failure "ambiguous-browser" (:message outcome))}
                 {"ok" true
                  "value" (proto/failure "not-connected" (:message outcome))})
        response (if (get parsed "ok")
                   (get parsed "value")
                   (get parsed "error"))
        json-out (if (= oc-kind "line")
                   (str (:line outcome) "\n")
                   (proto/encode response))
        ok? (true? (get response "ok"))]
    {:stdout (cond
               (true? (:json cmd)) json-out
               ok? (format-lines (render-success response cmd version))
               :else "")
     :stderr (if ok? "" (render-failure response))
     :status (exit-status response)}))
