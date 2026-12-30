(ns dtg.protocol
  "Protocol 2 constants, registries, pure data-driven closed schemas, and wire
  validators driven directly by spec/protocol-schema.json."
  (:require ["./spec_data.mjs" :refer [protocolSchema]]
            [clojure.string :as str]
            [dtg.json :as json]
            [dtg.json-logic :as jl]))

(def protocol-spec (js->clj protocolSchema))

(def protocol-version (get protocol-spec "protocolVersion"))
(def max-request-line-bytes (get protocol-spec "maxRequestLineBytes"))

(def commands (get protocol-spec "commands"))
(def error-codes (get protocol-spec "errorCodes"))
(def colors (get protocol-spec "colors"))
(def url-prefixes (get protocol-spec "urlPrefixes"))
(def refusals (get protocol-spec "refusals"))
(def depths (get protocol-spec "depths"))
(def apply-modes (get protocol-spec "applyModes"))
(def mismatch-policies (get protocol-spec "mismatchPolicies"))
(def node-kinds (get protocol-spec "nodeKinds"))
(def form-states (get protocol-spec "formStates"))
(def tab-statuses (get protocol-spec "tabStatuses"))
(def skip-reasons (get protocol-spec "skipReasons"))

(def window-fields (get-in protocol-spec ["fields" "window"]))
(def group-fields (get-in protocol-spec ["fields" "group"]))
(def tab-fields (get-in protocol-spec ["fields" "tab"]))

(def mutable-group-fields (get-in protocol-spec ["mutableFields" "group"]))
(def mutable-tab-fields (get-in protocol-spec ["mutableFields" "tab"]))

(def clearable-group-defaults (get-in protocol-spec ["clearableDefaults" "group"]))
(def clearable-tab-defaults (get-in protocol-spec ["clearableDefaults" "tab"]))

(def meta-caller-max-length (get-in protocol-spec ["limits" "metaCallerMaxLength"]))
(def meta-reason-max-length (get-in protocol-spec ["limits" "metaReasonMaxLength"]))
(def symbolic-ref-max-length (get-in protocol-spec ["limits" "symbolicRefMaxLength"]))
(def symbolic-ref-regex (re-pattern (get protocol-spec "symbolicRefPattern")))

(def ^:private max-quoted-length 64)
(def ^:private missing-sentinel ::missing)

(defn succeed [value]
  {"ok" true "value" value})

(defn fail [error]
  {"ok" false "error" error})

(defn failure
  "Constructs a canonical protocol 2 Failure response."
  ([code message]
   (array-map
    "protocol" protocol-version
    "ok" false
    "error" (array-map "code" code "message" message)))
  ([code message mismatches]
   (array-map
    "protocol" protocol-version
    "ok" false
    "error" (if (nil? mismatches)
              (array-map "code" code "message" message)
              (array-map "code" code "message" message "mismatches" mismatches)))))

(defn json-object? [v]
  (map? v))

(defn json-array? [v]
  (and (sequential? v) (not (map? v))))

(defn quote-str [text]
  (json/write-json
   (if (> (count text) max-quoted-length)
     (str (subs text 0 max-quoted-length) "…")
     text)))

(defn describe-val [v]
  (cond
    (identical? v missing-sentinel) "missing"
    (nil? v) "null"
    (string? v) (quote-str v)
    (or (number? v) (boolean? v)) (str v)
    (json-array? v) "an array"
    :else "an object"))

(defn non-neg-int? [v]
  (and (number? v) (js/Number.isSafeInteger v) (>= v 0)))

(defn finite-number? [v]
  (and (number? v) (js/Number.isFinite v)))

(defn to-window-id
  ([value] (to-window-id value "windowId"))
  ([value path]
   (if (non-neg-int? value)
     (succeed value)
     (fail (str "field " (json/write-json path) " must be a whole number of 0 or more")))))

(defn to-group-id
  ([value] (to-group-id value "groupId"))
  ([value path]
   (if (non-neg-int? value)
     (succeed value)
     (fail (str "field " (json/write-json path) " must be a whole number of 0 or more")))))

(defn to-tab-id
  ([value] (to-tab-id value "tabId"))
  ([value path]
   (if (non-neg-int? value)
     (succeed value)
     (fail (str "field " (json/write-json path) " must be a whole number of 0 or more")))))

(defn to-symbolic-ref
  ([value] (to-symbolic-ref value "ref"))
  ([value path]
   (if (and (string? value) (some? (re-matches symbolic-ref-regex value)))
     (succeed value)
     (fail (str "field " (json/write-json path)
                " must begin with \"$\" followed by 1 to 63 ASCII letters, digits, \"-\" or \"_\"")))))

(defn- has-control-char? [s]
  (let [n (count s)]
    (loop [i 0]
      (if (>= i n)
        false
        (let [code (.charCodeAt s i)]
          (if (or (<= code 0x1f) (== code 0x7f))
            true
            (recur (inc i))))))))

(defn- has-control-or-space? [s]
  (let [n (count s)]
    (loop [i 0]
      (if (>= i n)
        false
        (let [code (.charCodeAt s i)]
          (if (or (<= code 0x20) (== code 0x7f))
            true
            (recur (inc i))))))))

(defn- ascii-lower [s]
  (apply str
         (map (fn [ch]
                (let [code (.charCodeAt ch 0)]
                  (if (<= 65 code 90)
                    (js/String.fromCharCode (+ code 32))
                    ch)))
              s)))

(defn parse-whatwg-url
  "Parses a URL string with no spaces/backslashes into {:protocol :hostname :pathname}
  matching WHATWG URL.parse, or nil when malformed."
  [s]
  (when (and (string? s)
             (not (has-control-or-space? s))
             (not (str/includes? s "\\")))
    (when-let [u (js/URL.parse s)]
      {:protocol (.-protocol u)
       :hostname (.-hostname u)
       :pathname (.-pathname u)})))

(defn- enum-schema [items _label]
  (into [:enum {:error/message (str "must be one of " (str/join ", " items))}]
        items))

(def ^:private bool-schema
  [:boolean {:error/message "must be a boolean"}])

(def ^:private str-schema
  [:string {:error/message "must be a string"}])

(def ^:private non-empty-id-schema
  [:and
   str-schema
   [:fn {:error/message "must not be empty"}
    #(pos? (count %))]])

(def ^:private count-schema
  [:fn {:error/message "must be a whole number of 0 or more"}
   non-neg-int?])

(def ^:private finite-number-schema
  [:fn {:error/message "must be a finite number"}
   finite-number?])

(def ^:private clean-string-schema
  [:and
   str-schema
   [:fn {:error/message "must not hold a control character"}
    #(not (has-control-char? %))]])

(defn- bounded-text-schema [max-len]
  [:and
   str-schema
   [:fn {:error/message "must not be empty or only whitespace"}
    #(not (str/blank? %))]
   [:fn {:error/message "must not hold a control character"}
    #(not (has-control-char? %))]
   [:fn {:error/message (str "must be at most " max-len " characters")}
    #(<= (count %) max-len)]])

(def ^:private url-schema
  [:and
   str-schema
   [:fn {:error/message "must not hold a space or control character"}
    #(not (has-control-or-space? %))]
   [:fn {:error/message "must not hold a backslash"}
    #(not (str/includes? % "\\"))]
   [:fn {:error/message (str "must begin with " (str/join ", " url-prefixes))}
    (fn [s]
      (let [low (ascii-lower s)]
        (boolean (some #(str/starts-with? low %) url-prefixes))))]
   [:fn {:error/message "must be a URL"}
    #(some? (parse-whatwg-url %))]])

(def ^:private window-id-schema
  [:fn {:error/message "field \"windowId\" must be a whole number of 0 or more"}
   non-neg-int?])

(def ^:private group-id-schema
  [:fn {:error/message "field \"groupId\" must be a whole number of 0 or more"}
   non-neg-int?])

(def ^:private tab-id-schema
  [:fn {:error/message "field \"tabId\" must be a whole number of 0 or more"}
   non-neg-int?])

(def ^:private symbolic-ref-schema
  [:fn {:error/message "field \"ref\" must begin with \"$\" followed by 1 to 63 ASCII letters, digits, \"-\" or \"_\""}
   #(and (string? %) (some? (re-matches symbolic-ref-regex %)))])

(defn- rule-list-error [raw]
  (if (json-array? raw)
    (let [v (vec raw)]
      (loop [i 0]
        (when (< i (count v))
          (let [res (jl/parse-rule (nth v i) (str "[" i "]"))]
            (if (get res "ok")
              (recur (inc i))
              (get res "error"))))))
    (let [res (jl/parse-rule raw "rule")]
      (when-not (get res "ok")
        (get res "error")))))

(def ^:private rule-list-schema
  [:fn {:error/fn (fn [{:keys [value]} _]
                    (or (rule-list-error value) "invalid JsonLogic rule"))}
   #(nil? (rule-list-error %))])

(defn- seq-of [item-schema]
  [:and
   [:fn {:error/message "must be an array"} json-array?]
   [:sequential item-schema]])

(defn- nullable [inner-schema]
  [:maybe inner-schema])

(defn- field-projection-schema [allowed]
  (let [field-enum (enum-schema allowed "field")
        inc-map [:map {:closed true} ["include" (seq-of field-enum)]]
        exc-map [:map {:closed true} ["exclude" (seq-of field-enum)]]]
    [:and
     [:fn {:error/message "must specify either \"include\" or \"exclude\" (not both)"}
      (fn [v]
        (and (map? v)
             (not= (contains? v "include")
                   (contains? v "exclude"))))]
     [:multi {:dispatch (fn [v]
                          (if (contains? v "include") :include :exclude))}
      [:include inc-map]
      [:exclude exc-map]]]))

(def ^:private request-meta-schema
  [:map {:closed true}
   ["caller" {:optional true} (bounded-text-schema meta-caller-max-length)]
   ["reason" {:optional true} (bounded-text-schema meta-reason-max-length)]])

(def ^:private query-fields-schema
  [:map {:closed true}
   ["window" {:optional true} (field-projection-schema window-fields)]
   ["group" {:optional true} (field-projection-schema group-fields)]
   ["tab" {:optional true} (field-projection-schema tab-fields)]])

(def ^:private query-where-schema
  [:map {:closed true}
   ["window" {:optional true} rule-list-schema]
   ["group" {:optional true} rule-list-schema]
   ["tab" {:optional true} rule-list-schema]])

(def ^:private query-request-schema
  [:map {:closed true}
   ["protocol" [:= protocol-version]]
   ["command" [:= "query"]]
   ["meta" {:optional true} request-meta-schema]
   ["depth" {:optional true} (enum-schema depths "depth")]
   ["fields" {:optional true} query-fields-schema]
   ["where" {:optional true} query-where-schema]
   ["pruneEmpty" {:optional true} bool-schema]])

(def ^:private discarded-true-schema
  [:= {:error/message "must be true; Chrome reloads discarded tabs only when activated"}
   true])

(def ^:private ref-target-schema
  [:map {:closed true}
   ["ref" symbolic-ref-schema]])

(def ^:private window-target-schema
  [:multi {:dispatch (fn [v] (if (map? v) :ref :id))}
   [:ref ref-target-schema]
   [:id window-id-schema]])

(def ^:private group-target-schema
  [:multi {:dispatch (fn [v] (if (map? v) :ref :id))}
   [:ref ref-target-schema]
   [:id group-id-schema]])

(def ^:private tab-spec-schema
  [:map {:closed true}
   ["url" url-schema]
   ["pinned" {:optional true} bool-schema]
   ["discarded" {:optional true} discarded-true-schema]
   ["autoDiscardable" {:optional true} bool-schema]
   ["muted" {:optional true} bool-schema]])

(def ^:private tab-to-schema
  [:map {:closed true}
   ["url" {:optional true} url-schema]
   ["windowId" {:optional true} window-target-schema]
   ["groupId" {:optional true} (nullable group-target-schema)]
   ["index" {:optional true} count-schema]
   ["pinned" {:optional true} bool-schema]
   ["discarded" {:optional true} discarded-true-schema]
   ["autoDiscardable" {:optional true} bool-schema]
   ["muted" {:optional true} bool-schema]])

(def ^:private group-to-schema
  [:map {:closed true}
   ["windowId" {:optional true} window-target-schema]
   ["createWindow" {:optional true} bool-schema]
   ["title" {:optional true} (nullable clean-string-schema)]
   ["color" {:optional true} (enum-schema colors "color")]
   ["collapsed" {:optional true} bool-schema]
   ["tabs" {:optional true} (seq-of tab-spec-schema)]])

(def ^:private window-to-schema
  [:map {:closed true}
   ["url" {:optional true} url-schema]
   ["tabs" {:optional true} (seq-of tab-spec-schema)]])

(def ^:private common-change-entries
  [["ref" {:optional true} symbolic-ref-schema]
   ["when" {:optional true} rule-list-schema]
   ["mode" {:optional true} (enum-schema apply-modes "mode")]
   ["onMismatch" {:optional true} (enum-schema mismatch-policies "onMismatch")]
   ["force" {:optional true} bool-schema]])

(def ^:private window-change-schema
  (into [:map {:closed true}
         ["kind" [:= "window"]]
         ["id" {:optional true} window-id-schema]
         ["to" {:optional true} (nullable window-to-schema)]]
        common-change-entries))

(def ^:private group-change-schema
  (into [:map {:closed true}
         ["kind" [:= "group"]]
         ["id" {:optional true} group-id-schema]
         ["to" {:optional true} (nullable group-to-schema)]]
        common-change-entries))

(def ^:private tab-change-schema
  (into [:map {:closed true}
         ["kind" [:= "tab"]]
         ["id" {:optional true} tab-id-schema]
         ["to" {:optional true} (nullable tab-to-schema)]]
        common-change-entries))

(def ^:private apply-change-schema
  [:and
   [:fn {:error/message "must be an object"} map?]
   [:map ["kind" (enum-schema node-kinds "kind")]]
   [:multi {:dispatch #(get % "kind")}
    ["window" window-change-schema]
    ["group" group-change-schema]
    ["tab" tab-change-schema]]])

(def ^:private apply-request-schema
  [:map {:closed true}
   ["protocol" [:= protocol-version]]
   ["command" [:= "apply"]]
   ["changes" (seq-of apply-change-schema)]
   ["meta" {:optional true} request-meta-schema]
   ["mode" {:optional true} (enum-schema apply-modes "mode")]
   ["onMismatch" {:optional true} (enum-schema mismatch-policies "onMismatch")]
   ["dryRun" {:optional true} bool-schema]
   ["waitForLoad" {:optional true} bool-schema]
   ["require" {:optional true} rule-list-schema]])

;; Response and native-messaging envelope schemas

(def ^:private browser-info-schema
  [:map {:closed true}
   ["name" str-schema]
   ["version" str-schema]])

(def ^:private projected-tab-schema
  [:map {:closed true}
   ["kind" {:optional true} [:= "tab"]]
   ["id" {:optional true} tab-id-schema]
   ["windowId" {:optional true} window-id-schema]
   ["groupId" {:optional true} (nullable group-id-schema)]
   ["index" {:optional true} count-schema]
   ["url" {:optional true} str-schema]
   ["pendingUrl" {:optional true} (nullable str-schema)]
   ["title" {:optional true} str-schema]
   ["active" {:optional true} bool-schema]
   ["pinned" {:optional true} bool-schema]
   ["discarded" {:optional true} bool-schema]
   ["frozen" {:optional true} bool-schema]
   ["autoDiscardable" {:optional true} bool-schema]
   ["audible" {:optional true} bool-schema]
   ["muted" {:optional true} bool-schema]
   ["status" {:optional true} (enum-schema tab-statuses "status")]
   ["lastAccessed" {:optional true} (nullable finite-number-schema)]
   ["form" {:optional true} (enum-schema form-states "form")]])

(def ^:private projected-group-schema
  [:map {:closed true}
   ["kind" {:optional true} [:= "group"]]
   ["id" {:optional true} group-id-schema]
   ["windowId" {:optional true} window-id-schema]
   ["title" {:optional true} str-schema]
   ["color" {:optional true} (enum-schema colors "color")]
   ["collapsed" {:optional true} bool-schema]
   ["tabCount" {:optional true} count-schema]
   ["tabs" {:optional true} (seq-of projected-tab-schema)]])

(def ^:private projected-item-schema
  [:or projected-group-schema projected-tab-schema])

(def ^:private projected-window-schema
  [:map {:closed true}
   ["kind" {:optional true} [:= "window"]]
   ["id" {:optional true} window-id-schema]
   ["focused" {:optional true} bool-schema]
   ["activeTabId" {:optional true} (nullable tab-id-schema)]
   ["groupCount" {:optional true} count-schema]
   ["tabCount" {:optional true} count-schema]
   ["items" {:optional true} (seq-of projected-item-schema)]])

(def ^:private applied-outcome-schema
  [:map {:closed true}
   ["index" count-schema]
   ["kind" (enum-schema node-kinds "kind")]
   ["id" {:optional true} count-schema]
   ["ref" {:optional true} symbolic-ref-schema]
   ["newId" {:optional true} count-schema]
   ["detail" {:optional true} str-schema]])

(def ^:private unchanged-outcome-schema
  [:map {:closed true}
   ["index" count-schema]
   ["kind" (enum-schema node-kinds "kind")]
   ["id" {:optional true} count-schema]
   ["ref" {:optional true} symbolic-ref-schema]])

(def ^:private skipped-outcome-schema
  [:map {:closed true}
   ["index" count-schema]
   ["kind" (enum-schema node-kinds "kind")]
   ["reason" (enum-schema skip-reasons "reason")]
   ["message" str-schema]
   ["id" {:optional true} count-schema]
   ["ref" {:optional true} symbolic-ref-schema]
   ["failedRuleIndex" {:optional true} count-schema]])

(def ^:private failed-outcome-schema
  [:map {:closed true}
   ["index" count-schema]
   ["kind" (enum-schema node-kinds "kind")]
   ["code" (enum-schema error-codes "code")]
   ["message" str-schema]
   ["id" {:optional true} count-schema]
   ["ref" {:optional true} symbolic-ref-schema]])

(def ^:private mismatch-schema
  [:map {:closed true}
   ["scope" (enum-schema ["require" "change"] "scope")]
   ["index" count-schema]
   ["reason" (enum-schema skip-reasons "reason")]
   ["message" str-schema]
   ["kind" {:optional true} (enum-schema node-kinds "kind")]
   ["id" {:optional true} count-schema]
   ["failedRuleIndex" {:optional true} count-schema]])

(def ^:private failure-schema
  [:map {:closed true}
   ["protocol" [:= protocol-version]]
   ["ok" [:= false]]
   ["error" [:map {:closed true}
             ["code" (enum-schema error-codes "code")]
             ["message" str-schema]
             ["mismatches" {:optional true} (seq-of mismatch-schema)]]]])

(def ^:private query-success-schema
  [:map {:closed true}
   ["protocol" [:= protocol-version]]
   ["ok" [:= true]]
   ["command" [:= "query"]]
   ["capturedAt" finite-number-schema]
   ["extension" str-schema]
   ["browser" browser-info-schema]
   ["windows" {:optional true} (seq-of projected-window-schema)]])

(def ^:private apply-success-schema
  [:map {:closed true}
   ["protocol" [:= protocol-version]]
   ["ok" [:= true]]
   ["command" [:= "apply"]]
   ["dryRun" bool-schema]
   ["applied" (seq-of applied-outcome-schema)]
   ["unchanged" (seq-of unchanged-outcome-schema)]
   ["skipped" (seq-of skipped-outcome-schema)]
   ["failed" (seq-of failed-outcome-schema)]
   ["loading" count-schema]])

(def ^:private hello-schema
  [:map {:closed true}
   ["hello"
    [:and
     [:fn {:error/message "must be an object"} map?]
     [:fn {:error/message "must specify either \"protocol\" or \"refused\""}
      (fn [v]
        (not= (contains? v "protocol")
              (contains? v "refused")))]
     [:multi {:dispatch (fn [v] (if (contains? v "refused") :refused :protocol))}
      [:refused [:map {:closed true} ["refused" (enum-schema refusals "refused")]]]
      [:protocol [:map {:closed true} ["protocol" [:= protocol-version]]]]]]]])

(def ^:private request-envelope-schema
  [:map {:closed true}
   ["id" non-empty-id-schema]
   ["request" :any]])

(def ^:private response-envelope-schema
  [:map {:closed true}
   ["id" non-empty-id-schema]
   ["response" :any]])

;; Pure data-driven schema interpreter

(defn- split-props [args]
  (if (and (seq args) (map? (first args)))
    [(first args) (rest args)]
    [{} args]))

(defn- format-at-path [path msg]
  (let [dot-path (str/join "." (map str path))]
    (if (or (= dot-path "")
            (str/includes? msg (str "\"" dot-path "\"")))
      msg
      (str "field " (quote-str dot-path) ": " msg))))

(declare explain-schema)

(defn- explain-map [props entries value path]
  (if-not (json-object? value)
    (format-at-path path "must be an object")
    (let [closed? (true? (:closed props))
          parsed-entries (mapv (fn [entry]
                                 (if (= 3 (count entry))
                                   {:key (nth entry 0)
                                    :optional? (true? (:optional (nth entry 1)))
                                    :schema (nth entry 2)}
                                   {:key (nth entry 0)
                                    :optional? false
                                    :schema (nth entry 1)}))
                               entries)
          field-err (loop [xs parsed-entries]
                      (when (seq xs)
                        (let [{:keys [key optional? schema]} (first xs)
                              child-path (conj path key)]
                          (cond
                            (contains? value key)
                            (or (explain-schema schema (get value key) child-path)
                                (recur (rest xs)))

                            optional?
                            (recur (rest xs))

                            :else
                            (str "missing field " (quote-str (str/join "." (map str child-path))))))))]
      (or field-err
          (when closed?
            (let [allowed (into #{} (map :key) parsed-entries)]
              (loop [ks (keys value)]
                (when (seq ks)
                  (let [k (first ks)]
                    (if (contains? allowed k)
                      (recur (rest ks))
                      (str "unknown field "
                           (quote-str (str/join "." (map str (conj path k)))))))))))))))

(defn- explain-schema [schema value path]
  (if (= :any schema)
    nil
    (let [tag (first schema)
          [props body] (split-props (rest schema))]
      (case tag
        :any
        nil

        :=
        (let [expected (first body)]
          (when (not= value expected)
            (format-at-path path (or (:error/message props)
                                     (str "must equal " (describe-val expected))))))

        :enum
        (let [allowed (set body)]
          (when-not (contains? allowed value)
            (format-at-path path (or (:error/message props) "invalid value"))))

        :boolean
        (when-not (boolean? value)
          (format-at-path path (or (:error/message props) "must be a boolean")))

        :string
        (when-not (string? value)
          (format-at-path path (or (:error/message props) "must be a string")))

        :fn
        (let [pred (first body)]
          (when-not (pred value)
            (let [msg (if-let [ef (:error/fn props)]
                        (ef {:value value} nil)
                        (or (:error/message props) "invalid value"))]
              (format-at-path path msg))))

        :and
        (loop [xs body]
          (when (seq xs)
            (or (explain-schema (first xs) value path)
                (recur (rest xs)))))

        :or
        (loop [xs body
               first-err nil]
          (if (empty? xs)
            (or first-err (format-at-path path "invalid value"))
            (if-let [err (explain-schema (first xs) value path)]
              (recur (rest xs) (or first-err err))
              nil)))

        :maybe
        (when (some? value)
          (explain-schema (first body) value path))

        :sequential
        (if-not (json-array? value)
          (format-at-path path "must be an array")
          (let [item-schema (first body)
                v (vec value)
                n (count v)]
            (loop [i 0]
              (when (< i n)
                (or (explain-schema item-schema (nth v i) (conj path i))
                    (recur (inc i)))))))

        :multi
        (let [dk ((:dispatch props) value)
              branch (first (filter #(= dk (first %)) body))]
          (if (nil? branch)
            (format-at-path path "invalid value")
            (explain-schema (second branch) value path)))

        :map
        (explain-map props body value path)))))

(defn- parse-with [schema value]
  (if-let [err (explain-schema schema value [])]
    (fail err)
    (succeed value)))

(defn- normalize-rule-list [raw]
  (if (json-array? raw)
    (mapv #(get (jl/parse-rule %) "value") raw)
    [(get (jl/parse-rule raw) "value")]))

(defn- normalize-query-request [req]
  (if (contains? req "where")
    (update req "where"
            (fn [w]
              (reduce (fn [acc k]
                        (if (contains? acc k)
                          (update acc k normalize-rule-list)
                          acc))
                      w
                      ["window" "group" "tab"])))
    req))

(defn- normalize-apply-request [req]
  (cond-> req
    (contains? req "require")
    (update "require" normalize-rule-list)

    true
    (update "changes"
            (fn [changes]
              (mapv (fn [ch]
                      (if (contains? ch "when")
                        (update ch "when" normalize-rule-list)
                        ch))
                    changes)))))

(defn- validate-change-semantics [change path]
  (let [kind (get change "kind")
        has-id? (contains? change "id")
        has-ref? (contains? change "ref")
        has-to? (contains? change "to")
        has-when? (contains? change "when")
        to (get change "to")]
    (if has-id?
      (cond
        has-ref?
        (str "field " (quote-str (str path ".ref"))
             " is only valid when creating a node without \"id\"")

        (and (not has-to?) (not has-when?))
        (str "field " (quote-str path)
             " must specify \"to\" or \"when\" when \"id\" is given")

        (and (= kind "window") has-to? (some? to))
        (str "field " (quote-str (str path ".to"))
             " for an existing window may only be null (close) or omitted (assertion)")

        :else nil)
      (cond
        (or (not has-to?) (nil? to))
        (str "field " (quote-str (str path ".to"))
             " must be an object when creating a node without \"id\"")

        (and (= kind "tab") (not (contains? to "url")))
        (str "missing field " (quote-str (str path ".to.url"))
             " when creating a tab")

        (and (= kind "group")
             (or (not (contains? to "tabs"))
                 (empty? (get to "tabs"))))
        (str "field " (quote-str (str path ".to.tabs"))
             " must contain at least one tab when creating a group")

        (= kind "window")
        (let [has-url? (contains? to "url")
              has-tabs? (contains? to "tabs")]
          (cond
            (and has-url? has-tabs?)
            (str "field " (quote-str (str path ".to"))
                 " cannot specify both \"url\" and \"tabs\"")

            (and (not has-url?)
                 (or (not has-tabs?) (empty? (get to "tabs"))))
            (str "field " (quote-str (str path ".to"))
                 " must specify \"url\" or a non-empty \"tabs\" array when creating a window")

            :else nil))

        :else nil))))

(defn- ref-target? [v]
  (and (map? v) (string? (get v "ref"))))

(defn- check-ref-target [target expected-kind defined path]
  (when (ref-target? target)
    (let [r (get target "ref")
          owner (get defined r)]
      (cond
        (nil? owner)
        (str "field " (quote-str path)
             " references undefined symbolic ref " (quote-str r)
             " (refs must be created by an earlier change)")

        (not= owner expected-kind)
        (str "field " (quote-str path)
             " references " (quote-str r)
             " of kind " (quote-str owner)
             ", expected " (quote-str expected-kind))

        :else nil))))

(defn- validate-apply-domain [changes]
  (loop [idx 0
         defined {}]
    (if (>= idx (count changes))
      nil
      (let [change (nth changes idx)
            base (str "changes[" idx "]")
            kind (get change "kind")
            to (get change "to")
            sem-err (validate-change-semantics change base)]
        (if (some? sem-err)
          sem-err
          (let [win-err (when (and (some? to) (or (= kind "group") (= kind "tab")))
                          (check-ref-target (get to "windowId") "window" defined (str base ".to.windowId")))
                grp-err (when (and (nil? win-err) (some? to) (= kind "tab"))
                          (check-ref-target (get to "groupId") "group" defined (str base ".to.groupId")))]
            (cond
              (some? win-err) win-err
              (some? grp-err) grp-err
              (contains? change "ref")
              (let [r (get change "ref")]
                (if (contains? defined r)
                  (str "field " (quote-str (str base ".ref"))
                       " duplicates symbolic ref " (quote-str r))
                  (recur (inc idx) (assoc defined r kind))))
              :else
              (recur (inc idx) defined))))))))

(def ^:private command-set (set commands))

(defn validate-request
  "Validates a decoded protocol 2 request. Checks `protocol` first so clients
  on another protocol always receive `unsupported-protocol`."
  [value]
  (cond
    (not (json-object? value))
    (fail (failure "invalid-request" "request must be one JSON object"))

    (not (contains? value "protocol"))
    (fail (failure "unsupported-protocol"
                   (str "missing field \"protocol\"; this host speaks protocol " protocol-version)))

    (not= (get value "protocol") protocol-version)
    (fail (failure "unsupported-protocol"
                   (str "the request's protocol is "
                        (describe-val (get value "protocol"))
                        "; this host speaks protocol " protocol-version)))

    (not (contains? value "command"))
    (fail (failure "invalid-request" "missing field \"command\""))

    (not (contains? command-set (get value "command")))
    (fail (failure "invalid-request"
                   (str "field \"command\" must be one of " (str/join ", " commands))))

    (= (get value "command") "query")
    (let [parsed (parse-with query-request-schema value)]
      (if (get parsed "ok")
        (succeed (normalize-query-request (get parsed "value")))
        (fail (failure "invalid-request" (get parsed "error")))))

    :else
    (let [parsed (parse-with apply-request-schema value)]
      (if-not (get parsed "ok")
        (fail (failure "invalid-request" (get parsed "error")))
        (let [norm (normalize-apply-request (get parsed "value"))
              domain-err (validate-apply-domain (get norm "changes"))]
          (if (nil? domain-err)
            (succeed norm)
            (fail (failure "invalid-request" domain-err))))))))

(defn- malformed-response [message]
  (failure "internal" (str "malformed response: " message)))

(defn validate-response
  "Validates a decoded protocol 2 response."
  [value]
  (if-not (json-object? value)
    (fail (malformed-response "a response must be one JSON object"))
    (let [proto (get value "protocol" missing-sentinel)]
      (if (not= proto protocol-version)
        (fail (failure "unsupported-protocol"
                       (str "the response's protocol is "
                            (describe-val proto)
                            "; this client speaks protocol " protocol-version)))
        (let [ok-val (get value "ok")]
          (cond
            (not (boolean? ok-val))
            (fail (malformed-response "field \"ok\" must be true or false"))

            (false? ok-val)
            (let [parsed (parse-with failure-schema value)]
              (if (get parsed "ok")
                parsed
                (fail (malformed-response (get parsed "error")))))

            (not (contains? command-set (get value "command")))
            (fail (malformed-response
                   (str "field \"command\" must be one of " (str/join ", " commands))))

            (= (get value "command") "query")
            (let [parsed (parse-with query-success-schema value)]
              (if (get parsed "ok")
                parsed
                (fail (malformed-response (get parsed "error")))))

            :else
            (let [parsed (parse-with apply-success-schema value)]
              (if (get parsed "ok")
                parsed
                (fail (malformed-response (get parsed "error")))))))))))

(defn- envelope-fault [id code message]
  (fail {"id" id "failure" (failure code message)}))

(defn- envelope-id-of [value]
  (let [checked (parse-with non-empty-id-schema (get value "id"))]
    (when (get checked "ok")
      (get checked "value"))))

(defn- validate-hello [value]
  (let [body (get value "hello")]
    (if (and (map? body)
             (contains? body "protocol")
             (not= (get body "protocol") protocol-version))
      (envelope-fault
       nil
       "unsupported-protocol"
       (str "the host's protocol is "
            (describe-val (get body "protocol"))
            "; this extension speaks protocol " protocol-version))
      (let [parsed (parse-with hello-schema value)]
        (if (get parsed "ok")
          parsed
          (envelope-fault nil "internal" (str "malformed hello: " (get parsed "error"))))))))

(defn validate-host-message
  "Validates a native message from the host: hello or request envelope."
  [value]
  (cond
    (not (json-object? value))
    (envelope-fault nil "internal" "a native message must be a JSON object")

    (contains? value "hello")
    (validate-hello value)

    :else
    (let [shape (parse-with request-envelope-schema value)]
      (if-not (get shape "ok")
        (envelope-fault (envelope-id-of value)
                        "internal"
                        (str "malformed envelope: " (get shape "error")))
        (let [id (get-in shape ["value" "id"])
              req (validate-request (get-in shape ["value" "request"]))]
          (if (get req "ok")
            (succeed {"id" id "request" (get req "value")})
            (fail {"id" id "failure" (get req "error")})))))))

(defn validate-extension-message
  "Validates a native message from the extension: response envelope."
  [value]
  (if-not (json-object? value)
    (envelope-fault nil "internal" "a native message must be a JSON object")
    (let [shape (parse-with response-envelope-schema value)]
      (if-not (get shape "ok")
        (envelope-fault (envelope-id-of value)
                        "internal"
                        (str "malformed envelope: " (get shape "error")))
        (let [id (get-in shape ["value" "id"])
              resp (validate-response (get-in shape ["value" "response"]))]
          (if (get resp "ok")
            (succeed {"id" id "response" (get resp "value")})
            (fail {"id" id "failure" (get resp "error")})))))))

(defn- utf8-byte-length [text]
  (.-length (.encode (js/TextEncoder.) text)))

(defn- longer-than? [text limit]
  (cond
    (> (count text) limit) true
    (<= (* (count text) 3) limit) false
    :else (> (utf8-byte-length text) limit)))

(defn parse-request
  "Parses one NDJSON request line (without trailing newline)."
  [line]
  (if (longer-than? line max-request-line-bytes)
    (fail (failure "invalid-request"
                   (str "the request line is longer than " max-request-line-bytes " bytes")))
    (let [parsed (json/parse-json line)]
      (if (get parsed "ok")
        (validate-request (get parsed "value"))
        (fail (failure "invalid-request" "the request line is not valid JSON"))))))

(defn parse-response
  "Parses one NDJSON response line (without trailing newline)."
  [line]
  (let [parsed (json/parse-json line)]
    (if (get parsed "ok")
      (validate-response (get parsed "value"))
      (fail (failure "internal" "malformed response: the line is not valid JSON")))))

(defn encode
  "Encodes a protocol message as one NDJSON line terminated by \\n."
  [message]
  (str (json/write-json message) "\n"))
