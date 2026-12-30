(ns dtg.json-logic
  "Pure, eval-free JsonLogic 1.x parser and evaluator matching impl/ts/src/protocol/json-logic.ts."
  (:require [clojure.string :as str]
            [dtg.json :as json]))

(def json-logic-ops
  ["var"
   "missing"
   "missing_some"
   "and"
   "or"
   "!"
   "!!"
   "if"
   "==="
   "!=="
   "<"
   "<="
   ">"
   ">="
   "+"
   "-"
   "*"
   "/"
   "%"
   "min"
   "max"
   "in"
   "cat"
   "substr"
   "all"
   "some"
   "none"])

(def ^:private op-set (set json-logic-ops))
(def ^:private quantifier-ops #{"all" "some" "none"})
(def ^:private forbidden-keys #{"__proto__" "constructor" "prototype"})
(def ^:private loose-eq-hint
  {"==" "operator \"==\" is disallowed; use strict \"===\""
   "!=" "operator \"!=\" is disallowed; use strict \"!==\""})

(def max-rule-depth 32)
(def max-rule-nodes 512)
(def ^:private max-safe-integer 9007199254740991)
(def ^:private not-found ::not-found)

(defn- finite-number? [v]
  #?(:cljs (and (number? v) (js/Number.isFinite v))
     :default (and (number? v)
                   (Double/isFinite (double v)))))

(defn- normalize-number [v]
  #?(:cljs (if (== v 0) 0 v)
     :default (if (and (int? v) (<= (- max-safe-integer) v max-safe-integer))
                (long v)
                (let [d (double v)]
                  (if (and (Double/isFinite d)
                           (== d (Math/rint d))
                           (<= (double (- max-safe-integer)) d (double max-safe-integer)))
                    (long d)
                    d)))))

(defn- primitive? [v]
  (or (nil? v)
      (string? v)
      (boolean? v)
      (finite-number? v)))

(defn- json-array? [v]
  (and (sequential? v) (not (map? v))))

(defn- q [s]
  (json/write-json s))

(defn- validate-op-args [op arg path]
  (cond
    (= op "var")
    (cond
      (or (nil? arg) (= arg "") (string? arg) (number? arg))
      nil

      (json-array? arg)
      (let [cnt (count arg)]
        (if (or (zero? cnt) (> cnt 2))
          (str "field " (q path) " \"var\" array must have 1 or 2 elements")
          (let [k (first arg)]
            (if (or (nil? k) (string? k) (number? k))
              nil
              (str "field " (q (str path "[0]")) " must be a path string, number, or null")))))

      :else
      (str "field " (q path) " \"var\" argument must be a path string, number, null, or [path, default]"))

    (contains? quantifier-ops op)
    (if (and (json-array? arg) (= 2 (count arg)))
      nil
      (str "field " (q path) " " (q op) " requires a 2-element array [collection, predicate]"))

    (= op "missing_some")
    (if (and (json-array? arg) (= 2 (count arg)))
      nil
      (str "field " (q path) " \"missing_some\" requires a 2-element array [minRequired, keys]"))

    :else nil))

(declare parse-node)

(defn- parse-array [items path depth remaining]
  (loop [idx 0
         acc []
         budget remaining]
    (if (>= idx (count items))
      {:ok true :value acc :remaining budget}
      (let [parsed (parse-node (nth items idx)
                               (str path "[" idx "]")
                               (inc depth)
                               budget)]
        (if (:ok parsed)
          (recur (inc idx) (conj acc (:value parsed)) (:remaining parsed))
          parsed)))))

(defn- parse-node [value path depth remaining]
  (cond
    (> depth max-rule-depth)
    {:ok false
     :error (str "field " (q path) " exceeds maximum JsonLogic depth of " max-rule-depth)}

    (<= remaining 0)
    {:ok false
     :error (str "field " (q path) " exceeds maximum JsonLogic node count of " max-rule-nodes)}

    (and (number? value) (not (finite-number? value)))
    {:ok false
     :error (str "field " (q path) " must be a finite number")}

    (primitive? value)
    {:ok true
     :value (if (number? value) (normalize-number value) value)
     :remaining (dec remaining)}

    (json-array? value)
    (parse-array (vec value) path depth (dec remaining))

    (not (map? value))
    {:ok false
     :error (str "field " (q path) " must be a valid JsonLogic value")}

    (not= 1 (count value))
    {:ok false
     :error (str "field " (q path) " JsonLogic object must have exactly one operator key")}

    :else
    (let [[raw-k raw-arg] (first value)
          op (if (string? raw-k) raw-k (str raw-k))]
      (cond
        (contains? loose-eq-hint op)
        {:ok false
         :error (str "field " (q path) ": " (get loose-eq-hint op))}

        (not (contains? op-set op))
        {:ok false
         :error (str "field " (q path) " has unknown JsonLogic operator " (q op))}

        :else
        (let [child-path (if (= path "") op (str path "." op))
              parsed-arg (parse-node raw-arg child-path (inc depth) (dec remaining))]
          (if-not (:ok parsed-arg)
            parsed-arg
            (if-let [problem (validate-op-args op (:value parsed-arg) child-path)]
              {:ok false :error problem}
              {:ok true
               :value {op (:value parsed-arg)}
               :remaining (:remaining parsed-arg)})))))))

(defn parse-rule
  "Validates an untrusted JSON value as a strict JsonLogic 1.x rule."
  ([value] (parse-rule value "rule"))
  ([value path]
   (let [parsed (parse-node value path 0 max-rule-nodes)]
     (if (:ok parsed)
       {"ok" true "value" (:value parsed)}
       {"ok" false "error" (:error parsed)}))))

(defn truthy?
  "JsonLogic truthiness: empty array [] is falsy; otherwise JavaScript Boolean(value)."
  [value]
  (cond
    (nil? value) false
    (boolean? value) value
    (number? value) (and (not (zero? value))
                         #?(:cljs (not (js/Number.isNaN value))
                            :default (not (Double/isNaN (double value)))))
    (string? value) (not (empty? value))
    (json-array? value) (boolean (seq value))
    :else true))

(defn- parse-array-index [segment]
  (when (re-matches #"0|[1-9][0-9]*" segment)
    (try
      (let [n #?(:cljs (js/Number segment)
                 :default (Long/parseLong segment))]
        (when (and (>= n 0) (<= n max-safe-integer))
          n))
      (catch #?(:cljs :default :default Exception) _
        nil))))

(defn- lookup-path
  "Traverses dot-separated path segments over JSON maps and vectors.
  Returns `not-found` when missing so JSON `null` (`nil`) remains distinct from `undefined`."
  [data raw-path]
  (if (= raw-path "")
    data
    (reduce
     (fn [current segment]
       (cond
         (or (identical? current not-found) (nil? current))
         (reduced not-found)

         (contains? forbidden-keys segment)
         (reduced not-found)

         (json-array? current)
         (let [v (vec current)
               idx (parse-array-index segment)]
           (if (and (some? idx) (< idx (count v)))
             (nth v idx)
             (reduced not-found)))

         (and (map? current) (contains? current segment))
         (get current segment)

         :else
         (reduced not-found)))
     data
     (str/split raw-path #"\." -1))))

(defn- to-args [raw]
  (if (json-array? raw) (vec raw) [raw]))

(defn- to-number [value]
  (cond
    (number? value)
    (when (finite-number? value)
      (normalize-number value))

    (and (string? value) (not (str/blank? value)))
    #?(:cljs (let [n (js/Number value)]
               (when (js/Number.isFinite n)
                 (normalize-number n)))
       :default (let [trimmed (str/trim value)]
                  (try
                    (let [d (cond
                              (re-matches #"(?i)0x[0-9a-f]+" trimmed)
                              (double (Long/parseLong (subs trimmed 2) 16))
                              (re-matches #"(?i)0b[01]+" trimmed)
                              (double (Long/parseLong (subs trimmed 2) 2))
                              (re-matches #"(?i)0o[0-7]+" trimmed)
                              (double (Long/parseLong (subs trimmed 2) 8))
                              :else
                              (Double/parseDouble trimmed))]
                      (when (Double/isFinite d)
                        (normalize-number d)))
                    (catch Exception _
                      nil))))

    (boolean? value)
    (if value 1 0)

    :else nil))

(defn- js-strict-eq? [a b]
  (cond
    (and (number? a) (number? b))
    (and (finite-number? a) (finite-number? b) (== (double a) (double b)))

    (and (string? a) (string? b))
    (= a b)

    (and (boolean? a) (boolean? b))
    (= a b)

    (and (nil? a) (nil? b))
    true

    ;; In JavaScript, arrays and objects use reference identity for `===`;
    ;; distinct evaluated literals are never `===` unless identical.
    (or (json-array? a) (map? a) (json-array? b) (map? b))
    (identical? a b)

    :else false))

(defn- js-to-string [v]
  (cond
    (or (nil? v) (identical? v not-found)) ""
    (string? v) v
    (json-array? v) (str/join "," (map js-to-string v))
    (map? v) "[object Object]"
    (number? v) (str (normalize-number v))
    :else (str v)))

(defn- compare-pair [op left right]
  (let [a (to-number left)
        b (to-number right)]
    (if (or (nil? a) (nil? b))
      false
      (case op
        "<" (< a b)
        "<=" (<= a b)
        ">" (> a b)
        ">=" (>= a b)))))

(declare eval-rule)

(defn- compare-order [op raw-arg data]
  (let [values (mapv #(eval-rule % data) (to-args raw-arg))]
    (case (count values)
      2 (compare-pair op (nth values 0) (nth values 1))
      3 (and (compare-pair op (nth values 0) (nth values 1))
             (compare-pair op (nth values 1) (nth values 2)))
      false)))

(defn- eval-missing [keys-coll data]
  (into []
        (comp (map js-to-string)
              (filter (fn [k]
                        (let [found (lookup-path data k)]
                          (or (identical? found not-found)
                              (nil? found)
                              (= found ""))))))
        keys-coll))

(defn- trunc-long [n]
  #?(:cljs (js/Math.trunc n)
     :default (long n)))

(def ^:private evaluators
  {"var"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           k (first args)
           fallback (if (>= (count args) 2)
                      (eval-rule (nth args 1) data)
                      nil)]
       (if (or (nil? k) (= k ""))
         (if (identical? data not-found) fallback data)
         (let [found (lookup-path data (js-to-string k))]
           (if (identical? found not-found) fallback found)))))

   "missing"
   (fn [raw-arg data]
     (let [ks (mapcat (fn [node]
                        (let [ev (eval-rule node data)]
                          (if (json-array? ev) ev [ev])))
                      (to-args raw-arg))]
       (eval-missing ks data)))

   "missing_some"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           min-req (or (to-number (eval-rule (nth args 0) data)) 0)
           raw-ks (eval-rule (nth args 1) data)
           ks (if (json-array? raw-ks) (vec raw-ks) [raw-ks])
           missing (eval-missing ks data)
           present (- (count ks) (count missing))]
       (if (>= present min-req) [] missing)))

   "and"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (if (empty? args)
         true
         (loop [idx 0
                last-val true]
           (if (>= idx (count args))
             last-val
             (let [curr (eval-rule (nth args idx) data)]
               (if (truthy? curr)
                 (recur (inc idx) curr)
                 curr)))))))

   "or"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (if (empty? args)
         false
         (loop [idx 0
                last-val false]
           (if (>= idx (count args))
             last-val
             (let [curr (eval-rule (nth args idx) data)]
               (if (truthy? curr)
                 curr
                 (recur (inc idx) curr))))))))

   "!"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (not (truthy? (if (empty? args) false (eval-rule (nth args 0) data))))))

   "!!"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (truthy? (if (empty? args) false (eval-rule (nth args 0) data)))))

   "if"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           n (count args)]
       (loop [idx 0]
         (cond
           (>= idx n) nil
           (= idx (dec n)) (eval-rule (nth args idx) data)
           (truthy? (eval-rule (nth args idx) data)) (eval-rule (nth args (inc idx)) data)
           :else (recur (+ idx 2))))))

   "==="
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (if (= 2 (count args))
         (js-strict-eq? (eval-rule (nth args 0) data)
                        (eval-rule (nth args 1) data))
         false)))

   "!=="
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (if (= 2 (count args))
         (not (js-strict-eq? (eval-rule (nth args 0) data)
                             (eval-rule (nth args 1) data)))
         false)))

   "<" (fn [raw-arg data] (compare-order "<" raw-arg data))
   "<=" (fn [raw-arg data] (compare-order "<=" raw-arg data))
   ">" (fn [raw-arg data] (compare-order ">" raw-arg data))
   ">=" (fn [raw-arg data] (compare-order ">=" raw-arg data))

   "+"
   (fn [raw-arg data]
     (let [nums (mapv #(to-number (eval-rule % data)) (to-args raw-arg))]
       (if (some nil? nums)
         nil
         (let [res (reduce (fn [acc x] (+ (double acc) (double x))) 0.0 nums)]
           (when (finite-number? res)
             (normalize-number res))))))

   "-"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (case (count args)
         1 (when-let [v (to-number (eval-rule (nth args 0) data))]
             (normalize-number (- (double v))))
         2 (let [a (to-number (eval-rule (nth args 0) data))
                 b (to-number (eval-rule (nth args 1) data))]
             (when (and (some? a) (some? b))
               (let [res (- (double a) (double b))]
                 (when (finite-number? res)
                   (normalize-number res)))))
         nil)))

   "*"
   (fn [raw-arg data]
     (let [nums (mapv #(to-number (eval-rule % data)) (to-args raw-arg))]
       (if (or (empty? nums) (some nil? nums))
         nil
         (let [res (reduce (fn [acc x] (* (double acc) (double x))) 1.0 nums)]
           (when (finite-number? res)
             (normalize-number res))))))

   "/"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (when (= 2 (count args))
         (let [a (to-number (eval-rule (nth args 0) data))
               b (to-number (eval-rule (nth args 1) data))]
           (when (and (some? a) (some? b) (not (zero? b)))
             (let [res (/ (double a) (double b))]
               (when (finite-number? res)
                 (normalize-number res))))))))

   "%"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (when (= 2 (count args))
         (let [a (to-number (eval-rule (nth args 0) data))
               b (to-number (eval-rule (nth args 1) data))]
           (when (and (some? a) (some? b) (not (zero? b)))
             (let [res (rem (double a) (double b))]
               (when (finite-number? res)
                 (normalize-number res))))))))

   "min"
   (fn [raw-arg data]
     (let [nums (mapv #(to-number (eval-rule % data)) (to-args raw-arg))]
       (when (and (seq nums) (not-any? nil? nums))
         (normalize-number (reduce min nums)))))

   "max"
   (fn [raw-arg data]
     (let [nums (mapv #(to-number (eval-rule % data)) (to-args raw-arg))]
       (when (and (seq nums) (not-any? nil? nums))
         (normalize-number (reduce max nums)))))

   "in"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)]
       (if (not= 2 (count args))
         false
         (let [needle (eval-rule (nth args 0) data)
               haystack (eval-rule (nth args 1) data)]
           (cond
             (string? haystack)
             (and (string? needle) (str/includes? haystack needle))

             (json-array? haystack)
             (boolean (some #(js-strict-eq? needle %) haystack))

             :else false)))))

   "cat"
   (fn [raw-arg data]
     (apply str (map #(js-to-string (eval-rule % data)) (to-args raw-arg))))

   "substr"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           cnt (count args)]
       (if (or (< cnt 2) (> cnt 3))
         ""
         (let [raw-text (eval-rule (nth args 0) data)
               text (if (nil? raw-text) "" (js-to-string raw-text))
               start (to-number (eval-rule (nth args 1) data))]
           (if (nil? start)
             ""
             (let [n (count text)
                   s (trunc-long start)
                   from (min n (max 0 (if (neg? s) (+ n s) s)))
                   len (when (= cnt 3) (to-number (eval-rule (nth args 2) data)))]
               (if (nil? len)
                 (subs text from)
                 (let [l (trunc-long len)
                       end (min n (max from (if (neg? l) (+ n l) (+ from l))))]
                   (subs text from end)))))))))

   "all"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           coll (eval-rule (nth args 0) data)
           pred (nth args 1)]
       (and (json-array? coll)
            (boolean (seq coll))
            (every? #(truthy? (eval-rule pred %)) coll))))

   "some"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           coll (eval-rule (nth args 0) data)
           pred (nth args 1)]
       (and (json-array? coll)
            (boolean (some #(truthy? (eval-rule pred %)) coll)))))

   "none"
   (fn [raw-arg data]
     (let [args (to-args raw-arg)
           coll (eval-rule (nth args 0) data)
           pred (nth args 1)]
       (or (not (json-array? coll))
           (every? #(not (truthy? (eval-rule pred %))) coll))))})

(defn eval-rule
  "Evaluates a validated JsonLogic rule against `data`. Pure and total."
  [rule data]
  (cond
    (primitive? rule)
    (if (number? rule) (normalize-number rule) rule)

    (json-array? rule)
    (mapv #(eval-rule % data) rule)

    (map? rule)
    (let [[op arg] (first rule)]
      (if-let [f (get evaluators op)]
        (f arg data)
        nil))

    :else nil))

(defn eval-boolean
  "Evaluates a validated JsonLogic rule as a boolean using JsonLogic truthiness."
  [rule data]
  (truthy? (eval-rule rule data)))
