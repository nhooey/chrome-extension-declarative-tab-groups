(ns dtg.json
  "Thin browser- and Node-safe JSON parsing and serialization boundary.")

(defn parse-json
  "Parses a JSON string into string-keyed Clojure data, returning
  {\"ok\" true \"value\" v} or {\"ok\" false \"error\" msg} without throwing."
  [s]
  (if-not (string? s)
    {"ok" false "error" "JSON input must be a string"}
    (try
      {"ok" true "value" (js->clj (js/JSON.parse s))}
      (catch :default e
        {"ok" false "error" (or (ex-message e) "Invalid JSON")}))))

(defn write-json
  "Serializes Clojure data to a compact single-line JSON string matching JSON.stringify."
  [v]
  (js/JSON.stringify (clj->js v)))
