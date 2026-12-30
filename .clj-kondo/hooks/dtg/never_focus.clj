(ns hooks.dtg.never-focus
  "Static clj-kondo AST guards enforcing two invariants across ClojureScript sources:
  1. Only `dtg.extension.background` and `dtg.console.main` may reference `js/chrome`.
  2. Calls to `tab-strip` functions may never supply `:active`, `:highlighted`, or truthy `:focused`."
  (:require [clj-kondo.hooks-api :as api]
            [clojure.string :as str]))

(def allowed-chrome-namespaces
  #{'dtg.extension.background
    'dtg.console.main})

(def tab-strip-namespaces
  #{'dtg.extension.tab-strip
    'dtg.extension.narrow-tab-strip})

(def ^:private tab-strip-ns-names
  #{"tab-strip"
    "narrow-tab-strip"
    "dtg.extension.tab-strip"
    "dtg.extension.narrow-tab-strip"})

(def ^:private hooked-form-names
  #{'def 'defn 'defn- 'defonce 'fn 'let 'do
    'when 'when-not 'when-let 'when-some
    'if 'if-not 'if-let 'if-some 'cond 'case
    '.. 'doto '-> '->> 'some-> 'some->>})

(def ^:private core-namespaces
  #{'cljs.core 'clojure.core})

(defn- scan-trigger? [{:keys [ns name]}]
  (and (contains? core-namespaces ns)
       (contains? hooked-form-names name)))

(defn- safe-sexpr [node]
  (try
    (api/sexpr node)
    (catch Exception _
      ::unreadable)))

(defn- chrome-symbol? [x]
  (and (symbol? x)
       (= "js" (namespace x))
       (or (= "chrome" (name x))
           (str/starts-with? (name x) "chrome."))))

(defn- contains-tab-strip-receiver? [node]
  (when (api/node? node)
    (or (and (api/token-node? node)
             (contains? #{'tab-strip 'narrow-tab-strip} (safe-sexpr node)))
        (boolean (some contains-tab-strip-receiver? (:children node))))))

(defn- tab-strip-call? [list-node]
  (let [children (:children list-node)
        head (first children)]
    (when (some? head)
      (cond
        (api/token-node? head)
        (let [sym (safe-sexpr head)]
          (if-not (symbol? sym)
            false
            (or (and (str/starts-with? (name sym) ".")
                     (some contains-tab-strip-receiver? (take 2 (rest children))))
                (contains? tab-strip-ns-names (namespace sym))
                (let [resolved (api/resolve {:name sym})]
                  (contains? tab-strip-namespaces (:ns resolved))))))

        (api/list-node? head)
        (contains-tab-strip-receiver? head)

        :else false))))

(defn- check-map-focus-keys! [map-node]
  (doseq [[k-node v-node] (partition 2 (:children map-node))]
    (let [k (when (or (api/keyword-node? k-node)
                      (api/string-node? k-node))
              (safe-sexpr k-node))]
      (cond
        (contains? #{:active "active"} k)
        (api/reg-finding!
         (assoc (meta k-node)
                :type :dtg/never-focus
                :message "tab-strip calls may never supply :active"))

        (contains? #{:highlighted "highlighted"} k)
        (api/reg-finding!
         (assoc (meta k-node)
                :type :dtg/never-focus
                :message "tab-strip calls may never supply :highlighted"))

        (and (contains? #{:focused "focused"} k)
             (or (nil? v-node)
                 (not (false? (safe-sexpr v-node)))))
        (api/reg-finding!
         (assoc (meta k-node)
                :type :dtg/never-focus
                :message "tab-strip calls may never supply truthy :focused"))))))

(defn- walk-focus-maps! [node]
  (when (and (api/node? node) (not (api/quote-node? node)))
    (when (api/map-node? node)
      (check-map-focus-keys! node))
    (doseq [child (:children node)]
      (walk-focus-maps! child))))

(defn- walk-ast! [ctx node]
  (when (and (api/node? node) (not (api/quote-node? node)))
    (when (and (= :cljs (:lang ctx))
               (not (contains? allowed-chrome-namespaces (:ns ctx)))
               (api/token-node? node)
               (chrome-symbol? (safe-sexpr node)))
      (api/reg-finding!
       (assoc (meta node)
              :type :dtg/chrome-global
              :message (str "Direct js/chrome reference in " (:ns ctx)
                            " is forbidden; only dtg.extension.background and dtg.console.main may reference js/chrome"))))
    (when (and (= :cljs (:lang ctx))
               (api/list-node? node)
               (tab-strip-call? node))
      (doseq [arg (rest (:children node))]
        (walk-focus-maps! arg)))
    (doseq [child (:children node)]
      (walk-ast! ctx child))))

(defn check-form [ctx]
  (let [trigger-depth (count (filter scan-trigger? (api/callstack)))]
    (when (<= trigger-depth 1)
      (walk-ast! ctx (:node ctx))))
  ctx)
