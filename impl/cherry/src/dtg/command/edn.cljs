(ns dtg.command.edn
  "Minimal pure EDN parser and formatter for `review-queue` queues and output."
  (:require [clojure.string :as str]
            [dtg.json :as json]))

(def ^:private whitespace #{" " "\t" "\n" "\r" ","})
(def ^:private delimiters (into whitespace ["[" "]" "{" "}" "(" ")" "\"" ";"]))
(def ^:private string-escapes
  {"\"" "\""
   "\\" "\\"
   "n" "\n"
   "r" "\r"
   "t" "\t"
   "b" "\b"
   "f" "\f"})
(def ^:private atom-literals
  {"nil" nil
   "true" true
   "false" false})
(def ^:private keyword-value-keys #{"kind"})

(defn- char-at [text idx]
  (when (< idx (count text))
    (.charAt text idx)))

(defn- skip-trivia [{:keys [text index]}]
  (let [n (count text)]
    (loop [i index]
      (if (>= i n)
        {:text text :index i}
        (let [ch (.charAt text i)]
          (cond
            (contains? whitespace ch)
            (recur (inc i))

            (= ch ";")
            (let [after-comment (loop [j i]
                                  (if (or (>= j n) (= "\n" (.charAt text j)))
                                    j
                                    (recur (inc j))))]
              (recur after-comment))

            :else
            {:text text :index i}))))))

(defn- parse-string [{:keys [text index]}]
  (let [n (count text)]
    (loop [i (inc index)
           acc []]
      (if (>= i n)
        (throw (ex-info (str "unterminated string at position " index) {}))
        (let [ch (.charAt text i)]
          (cond
            (= ch "\"")
            {:value (apply str acc) :next {:text text :index (inc i)}}

            (= ch "\\")
            (let [esc-idx (inc i)
                  esc (char-at text esc-idx)]
              (cond
                (nil? esc)
                (throw (ex-info (str "unterminated string escape at position " esc-idx) {}))

                (contains? string-escapes esc)
                (recur (inc esc-idx) (conj acc (get string-escapes esc)))

                (= esc "u")
                (let [hex (subs text (inc esc-idx) (min n (+ esc-idx 5)))]
                  (if (some? (re-matches #"[0-9a-fA-F]{4}" hex))
                    (recur (+ esc-idx 5)
                           (conj acc (js/String.fromCharCode (js/Number.parseInt hex 16))))
                    (throw (ex-info (str "invalid unicode escape \\u" hex " at position " esc-idx) {}))))

                :else
                (throw (ex-info (str "unknown escape \\" esc " at position " esc-idx) {}))))

            :else
            (recur (inc i) (conj acc ch))))))))

(declare parse-value)

(defn- parse-sequence [state closing]
  (let [text (:text state)
        start (:index state)
        n (count text)]
    (loop [cursor (skip-trivia {:text text :index (inc start)})
           items []]
      (if (>= (:index cursor) n)
        (throw (ex-info (str "unterminated " closing " at position " start) {}))
        (if (= closing (.charAt text (:index cursor)))
          {:items items :next {:text text :index (inc (:index cursor))}}
          (let [parsed (parse-value cursor)]
            (recur (skip-trivia (:next parsed))
                   (conj items (:value parsed)))))))))

(defn- parse-map [state]
  (let [{:keys [items next]} (parse-sequence state "}")
        cnt (count items)]
    (when (odd? cnt)
      (throw (ex-info (str "map has an odd number of forms at position " (:index state)) {})))
    (loop [i 0
           acc (array-map)]
      (if (>= i cnt)
        {:value acc :next next}
        (let [k (nth items i)
              v (nth items (inc i))]
          (if-not (string? k)
            (throw (ex-info (str "map key must be a keyword or string at position " (:index state)) {}))
            (recur (+ i 2) (assoc acc k v))))))))

(defn- parse-atom [{:keys [text index]}]
  (let [n (count text)
        end (loop [i index]
              (if (or (>= i n) (contains? delimiters (.charAt text i)))
                i
                (recur (inc i))))
        token (subs text index end)
        nxt {:text text :index end}]
    (cond
      (contains? atom-literals token)
      {:value (get atom-literals token) :next nxt}

      (str/starts-with? token ":")
      (let [kw (subs token 1)]
        (when (= kw "")
          (throw (ex-info (str "empty keyword at position " index) {})))
        {:value kw :next nxt})

      (some? (re-matches #"[+-]?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?" token))
      {:value (js/Number token) :next nxt}

      :else
      {:value token :next nxt})))

(defn- parse-bracketed [closing]
  (fn [state]
    (let [{:keys [items next]} (parse-sequence state closing)]
      {:value items :next next})))

(def ^:private value-parsers
  {"\"" parse-string
   "[" (parse-bracketed "]")
   "(" (parse-bracketed ")")
   "{" parse-map})

(defn- parse-value [raw-state]
  (let [state (skip-trivia raw-state)
        ch (char-at (:text state) (:index state))]
    (cond
      (nil? ch)
      (throw (ex-info (str "unexpected end of EDN at position " (:index state)) {}))

      (contains? value-parsers ch)
      ((get value-parsers ch) state)

      (and (= ch "#") (= "{" (char-at (:text state) (inc (:index state)))))
      ((parse-bracketed "}") {:text (:text state) :index (inc (:index state))})

      :else
      (parse-atom state))))

(defn parse-edn
  "Parses a single EDN value from `text` into string-keyed Clojure data."
  [text]
  (let [parsed (parse-value {:text text :index 0})
        trailing (skip-trivia (:next parsed))]
    (when (< (:index trailing) (count (:text trailing)))
      (throw (ex-info (str "unexpected trailing EDN at position " (:index trailing)) {})))
    (:value parsed)))

(defn- format-value [value indent as-keyword?]
  (cond
    (nil? value)
    "nil"

    (or (boolean? value) (number? value))
    (str value)

    (string? value)
    (if as-keyword? (str ":" value) (json/write-json value))

    (and (sequential? value) (not (map? value)))
    (let [v (vec value)]
      (if (empty? v)
        "[]"
        (let [pad (apply str (repeat (inc indent) " "))
              items (mapv #(format-value % (inc indent) false) v)
              joined (str/join " " items)]
          (if (and (every? #(not (str/includes? % "\n")) items)
                   (< (count joined) 60))
            (str "[" joined "]")
            (str "[" (str/join (str "\n" pad) items) "]")))))

    (map? value)
    (let [entries (vec value)]
      (if (empty? entries)
        "{}"
        (let [pad (apply str (repeat (inc indent) " "))
              pairs (mapv (fn [[k v]]
                            (let [ks (if (keyword? k) (name k) (str k))]
                              (str ":" ks " "
                                   (format-value v
                                                 (+ indent (count ks) 3)
                                                 (contains? keyword-value-keys ks)))))
                          entries)
              joined (str/join ", " pairs)]
          (if (and (every? #(not (str/includes? % "\n")) pairs)
                   (< (count joined) 60))
            (str "{" joined "}")
            (str "{" (str/join (str ",\n" pad) pairs) "}")))))

    :else
    (json/write-json (str value))))

(defn format-edn
  "Formats string-keyed Clojure data as readable EDN."
  [value]
  (format-value value 0 false))
