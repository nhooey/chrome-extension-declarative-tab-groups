(ns dtg.query
  "Pure synchronous `query` evaluator: filters windows, groups, and tabs
  with JsonLogic `where`, applies `pruneEmpty`, truncates to `depth`, and
  projects per-node `fields` (`include` / `exclude`) deterministically."
  (:require [dtg.json-logic :as jl]
            [dtg.protocol :as proto]))

(defn query-needs-forms
  "Whether `request` requires running the unsubmitted-form check on observed tabs."
  [request]
  (let [depth (get request "depth")]
    (if (contains? #{"meta" "windows" "groups"} depth)
      false
      (let [inc-fields (get-in request ["fields" "tab" "include"])]
        (boolean (and (sequential? inc-fields)
                      (some #{"form"} inc-fields)))))))

(defn- matches-all? [rules data]
  (or (nil? rules)
      (every? #(jl/eval-boolean % data) rules)))

(defn- project-object [source projection structural-keys]
  (cond
    (nil? projection)
    source

    (contains? projection "include")
    (let [keep-set (into (set (get projection "include")) structural-keys)]
      (into {}
            (filter (fn [[k _]] (contains? keep-set k)))
            source))

    :else
    (let [drop-set (set (get projection "exclude"))]
      (into {}
            (remove (fn [[k _]] (contains? drop-set k)))
            source))))

(defn- project-tab [tab projection]
  (project-object tab projection []))

(defn- project-group [group tabs depth projection]
  (let [with-depth (if (= depth "tabs")
                     (assoc group "tabs" (or tabs []))
                     (dissoc group "tabs"))
        excluded? (and (some? projection)
                       (contains? projection "exclude")
                       (boolean (some #{"tabs"} (get projection "exclude"))))
        structural (if (and (= depth "tabs") (not excluded?))
                     ["tabs"]
                     [])]
    (project-object with-depth projection structural)))

(defn- project-window [win items depth projection]
  (let [with-depth (if (= depth "windows")
                     (dissoc win "items")
                     (assoc win "items" (or items [])))
        excluded? (and (some? projection)
                       (contains? projection "exclude")
                       (boolean (some #{"items"} (get projection "exclude"))))
        structural (if (and (not= depth "windows") (not excluded?))
                     ["items"]
                     [])]
    (project-object with-depth projection structural)))

(defn evaluate-query
  "Evaluates `request` purely against observed `state`."
  [state request]
  (let [depth (get request "depth" "tabs")
        base {"protocol" proto/protocol-version
              "ok" true
              "command" "query"
              "capturedAt" (get state "capturedAt")
              "extension" (get state "extension")
              "browser" (get state "browser")}]
    (if (= depth "meta")
      base
      (let [now (get state "capturedAt")
            where-window (get-in request ["where" "window"])
            where-group (get-in request ["where" "group"])
            where-tab (get-in request ["where" "tab"])
            win-proj (get-in request ["fields" "window"])
            grp-proj (get-in request ["fields" "group"])
            tab-proj (get-in request ["fields" "tab"])
            filters-deeper? (or (boolean (seq where-group))
                                (boolean (seq where-tab)))
            prune-empty? (if (contains? request "pruneEmpty")
                           (boolean (get request "pruneEmpty"))
                           filters-deeper?)
            windows
            (into []
                  (mapcat
                   (fn [win]
                     (if-not (matches-all? where-window {"now" now "window" win})
                       []
                       (if (= depth "windows")
                         [(project-window win nil depth win-proj)]
                         (let [items
                               (into []
                                     (mapcat
                                      (fn [item]
                                        (if (= "group" (get item "kind"))
                                          (if-not (matches-all? where-group {"now" now "window" win "group" item})
                                            []
                                            (if (= depth "groups")
                                              [(project-group item nil depth grp-proj)]
                                              (let [matched-tabs
                                                    (->> (get item "tabs")
                                                         (filter #(matches-all? where-tab
                                                                                {"now" now
                                                                                 "window" win
                                                                                 "group" item
                                                                                 "tab" %}))
                                                         (mapv #(project-tab % tab-proj)))]
                                                (if (and prune-empty?
                                                         (seq where-tab)
                                                         (empty? matched-tabs))
                                                  []
                                                  [(project-group item matched-tabs depth grp-proj)]))))
                                          ;; Ungrouped tab
                                          (cond
                                            (= depth "groups") []
                                            (seq where-group) []
                                            (not (matches-all? where-tab
                                                               {"now" now
                                                                "window" win
                                                                "group" nil
                                                                "tab" item})) []
                                            :else [(project-tab item tab-proj)]))))
                                     (get win "items"))]
                           (if (and prune-empty? filters-deeper? (empty? items))
                             []
                             [(project-window win items depth win-proj)]))))))
                  (get state "windows"))]
        (assoc base "windows" windows)))))
