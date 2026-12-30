(ns dtg.eval-core
  "Dev-only NDJSON harness exposing pure `.cljc` core modules over stdin/stdout
  for cross-track conformance and test.check differential fuzzing."
  (:require #?@(:cljs []
                :default [[clojure.string :as str]
                          [dtg.json :as json]])
            [dtg.compile-apply :as compile-apply]
            [dtg.connection :as connection]
            [dtg.discover :as discover]
            [dtg.history :as history]
            [dtg.json-logic :as jl]
            [dtg.lines :as lines]
            [dtg.protocol :as proto]
            [dtg.query :as query]
            [dtg.review-queue-core :as rq]
            [dtg.router :as router]
            [dtg.state :as state]))

(defn- parse-client-id [s]
  #?(:cljs (js/Number s)
     :default (Long/parseLong (str s))))

(defn- hydrate-router-state [raw]
  (let [raw-clients (or (get raw "clients") {})
        clients (into (array-map)
                      (map (fn [[k client]]
                             [(parse-client-id k)
                              {"lines" {"chunks" (mapv lines/utf8-encode
                                                       (get-in client ["lines" "chunks"] []))
                                        "length" (get-in client ["lines" "length"] 0)
                                        "overflowed" (boolean (get-in client ["lines" "overflowed"]))}
                               "queue" (vec (get client "queue" []))
                               "closing" (boolean (get client "closing"))}]))
                      (sort-by (fn [[k _]] (parse-client-id k)) raw-clients))
        pending (into (array-map) (or (get raw "pending") {}))]
    {"nextId" (get raw "nextId")
     "clients" clients
     "pending" pending
     "stopped" (boolean (get raw "stopped"))}))

(defn- serialize-router-state [st]
  {"nextId" (get st "nextId")
   "clients" (into {}
                   (map (fn [[id client]]
                          [(str id)
                           {"lines" {"chunks" (mapv lines/utf8-decode
                                                    (get-in client ["lines" "chunks"] []))
                                     "length" (get-in client ["lines" "length"] 0)
                                     "overflowed" (boolean (get-in client ["lines" "overflowed"]))}
                            "queue" (vec (get client "queue" []))
                            "closing" (boolean (get client "closing"))}]))
                   (get st "clients"))
   "pending" (into {} (get st "pending"))
   "stopped" (boolean (get st "stopped"))})

(defn- require-valid-request [request]
  (let [checked (proto/validate-request request)]
    (if (get checked "ok")
      (get checked "value")
      (throw (ex-info (str "invalid request: " (get-in checked ["error" "error" "message"]))
                      {:checked checked})))))

(defn dispatch-eval-op
  "Pure dispatcher for all 16 `spec/vectors/*.json` and differential ops."
  [op input]
  (case op
    "validate-request"
    (proto/validate-request input)

    "validate-response"
    (proto/validate-response input)

    "validate-host-message"
    (proto/validate-host-message input)

    "validate-extension-message"
    (proto/validate-extension-message input)

    "parse-rule"
    (jl/parse-rule input)

    "eval-rule"
    (let [parsed (jl/parse-rule (get input "rule"))]
      (if (get parsed "ok")
        (jl/eval-rule (get parsed "value") (get input "data"))
        (throw (ex-info (str "invalid rule: " (get parsed "error"))
                        {:parsed parsed}))))

    "query-needs-forms"
    (query/query-needs-forms (require-valid-request input))

    "evaluate-query"
    (query/evaluate-query
     (state/hydrate-browser-state (get input "state"))
     (require-valid-request (get input "request")))

    "compile-apply"
    (compile-apply/compile-apply
     (state/hydrate-browser-state (get input "state"))
     (require-valid-request (get input "request"))
     (boolean (get input "fileAccessAllowed")))

    "summarize-query"
    (history/summarize-query (get input "request") (get input "response"))

    "summarize-apply"
    (history/summarize-apply
     (get input "request")
     (get input "response")
     (get input "affectedTabs"))

    "append-history"
    (history/append-history
     (get input "existing")
     (get input "entry")
     (get input "maxEntries"))

    "connection-step"
    (connection/transition (get input "state") (get input "event"))

    "router-step"
    (let [raw-event (get input "event")
          hydrated-event (if (= "data" (get raw-event "kind"))
                           {"kind" "data"
                            "client" (get raw-event "client")
                            "chunk" (lines/utf8-encode (get raw-event "text"))}
                           raw-event)
          next-step (router/route (hydrate-router-state (get input "state")) hydrated-event)]
      {"state" (serialize-router-state (get next-step "state"))
       "effects" (get next-step "effects")})

    "select-socket"
    (discover/resolve-target (get input "hosts") (get input "selector"))

    "reconcile-review-queue"
    (let [action (get input "action")]
      (case action
        "plan"
        (rq/plan (get input "size") (rq/normalize (get input "items")))

        "needs-set"
        (rq/needs-set (get input "pages") (get input "targetUrls"))

        "problems"
        (rq/problems (rq/normalize (get input "items")))

        "extract-named-group"
        (rq/extract-named-group (get input "data") (get input "title"))

        (throw (ex-info (str "unknown review-queue action: " action) {:action action}))))

    (throw (ex-info (str "unknown eval-core op: " op) {:op op}))))

#?(:cljs nil
   :default
   (defn -main [& _args]
     (let [rdr (java.io.BufferedReader. *in*)]
       (loop []
         (when-let [raw-line (.readLine rdr)]
           (let [line (str/trim raw-line)]
             (when-not (empty? line)
               (let [resp (try
                            (let [parsed (json/parse-json line)]
                              (if-not (get parsed "ok")
                                {"ok" false "error" (get parsed "error")}
                                (let [msg (get parsed "value")
                                      op (when (map? msg) (get msg "op"))]
                                  (if-not (string? op)
                                    {"ok" false "error" "input line must be an object with string \"op\""}
                                    {"ok" true "result" (dispatch-eval-op op (get msg "input"))}))))
                            (catch Throwable t
                              {"ok" false "error" (or (ex-message t) (str t))}))]
                 (.write *out* ^String (str (json/write-json resp) "\n"))
                 (.flush *out*))))
           (recur))))))
