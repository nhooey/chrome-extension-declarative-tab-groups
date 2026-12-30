(ns dtg.compile-apply
  "Pure synchronous `apply` compiler: evaluates batch `require` rules,
  per-change existence, `when` preconditions, Chrome eligibility, form
  safety, and `patch` vs. `replace` semantic diffs against `BrowserState`,
  emitting deterministic non-focusing steps with `discard-tab` last."
  (:require [clojure.string :as str]
            [dtg.json :as json]
            [dtg.json-logic :as jl]
            [dtg.protocol :as proto]
            [dtg.steps :as steps]))

(defn- file-url? [value]
  (= "file:" (:protocol (proto/parse-whatwg-url value))))

(defn apply-needs-file-access
  "Whether any URL in `request` uses the `file:` scheme."
  [request]
  (boolean
   (some (fn [change]
           (let [to (get change "to")
                 kind (get change "kind")]
             (when (some? to)
               (case kind
                 "tab" (and (contains? to "url") (file-url? (get to "url")))
                 "group" (boolean (some #(file-url? (get % "url")) (get to "tabs")))
                 "window" (or (and (contains? to "url") (file-url? (get to "url")))
                              (boolean (some #(file-url? (get % "url")) (get to "tabs"))))
                 false))))
         (get request "changes"))))

(defn apply-form-target-ids
  "Returns the set of tab IDs requiring an unsubmitted-form check before
  compiling `request` against `state`."
  [state request]
  (let [batch-mode (get request "mode" "patch")]
    (into #{}
          (mapcat
           (fn [change]
             (if (or (true? (get change "force"))
                     (not (contains? change "id")))
               []
               (let [mode (get change "mode" batch-mode)
                     kind (get change "kind")
                     id-str (str (get change "id"))
                     has-to? (contains? change "to")
                     to (get change "to")]
                 (case kind
                   "tab"
                   (if-let [tab (get-in state ["byId" "tab" id-str])]
                     (let [destructive? (or (and has-to? (nil? to))
                                            (and (some? to)
                                                 (or (true? (get to "discarded"))
                                                     (and (contains? to "url")
                                                          (not= (get to "url") (get tab "url"))))))]
                       (if destructive? [(get tab "id")] []))
                     [])

                   "group"
                   (if-let [group (get-in state ["byId" "group" id-str])]
                     (let [touches-tabs? (or (and has-to? (nil? to))
                                             (and (some? to)
                                                  (or (contains? to "tabs")
                                                      (= mode "replace"))))]
                       (if touches-tabs?
                         (mapv #(get % "id") (get group "tabs"))
                         []))
                     [])

                   "window"
                   (let [win (get-in state ["byId" "window" id-str])]
                     (if (or (nil? win) (not (and has-to? (nil? to))))
                       []
                       (mapcat (fn [item]
                                 (if (= "group" (get item "kind"))
                                   (mapv #(get % "id") (get item "tabs"))
                                   [(get item "id")]))
                               (get win "items"))))

                   [])))))
          (get request "changes"))))

(defn- first-failing-rule [rules data]
  (let [n (count rules)]
    (loop [i 0]
      (if (>= i n)
        nil
        (if (jl/eval-boolean (nth rules i) data)
          (recur (inc i))
          i)))))

(defn- resolve-window-handle [state target-present? target]
  (cond
    (not target-present?)
    (when-let [wid (get state "lastFocusedWindowId")]
      {"kind" "id" "id" wid})

    (map? target)
    {"kind" "ref" "ref" (get target "ref")}

    (some? (get-in state ["byId" "window" (str target)]))
    {"kind" "id" "id" target}

    :else nil))

(defn- resolve-group-handle [state target]
  (cond
    (map? target)
    {"kind" "ref" "ref" (get target "ref")}

    (some? (get-in state ["byId" "group" (str target)]))
    {"kind" "id" "id" target}

    :else nil))

(defn- group-title-of [state group-id]
  (when (some? group-id)
    (get-in state ["byId" "group" (str group-id) "title"])))

(defn- tab-matches-spec? [tab spec]
  (and (= (get tab "url") (get spec "url"))
       (or (not (contains? spec "pinned"))
           (= (get tab "pinned") (get spec "pinned")))
       (or (not (contains? spec "autoDiscardable"))
           (= (get tab "autoDiscardable") (get spec "autoDiscardable")))
       (or (not (contains? spec "muted"))
           (= (get tab "muted") (get spec "muted")))
       (or (not (true? (get spec "discarded")))
           (true? (get tab "discarded")))))

(def ^:private empty-draft
  {:main-steps []
   :discard-steps []
   :opened-for-load []
   :applied []
   :unchanged []
   :mismatches []
   :affected-tabs []})

(defn- merge-drafts [a b]
  {:main-steps (into (:main-steps a) (:main-steps b))
   :discard-steps (into (:discard-steps a) (:discard-steps b))
   :opened-for-load (into (:opened-for-load a) (:opened-for-load b))
   :applied (into (:applied a) (:applied b))
   :unchanged (into (:unchanged a) (:unchanged b))
   :mismatches (into (:mismatches a) (:mismatches b))
   :affected-tabs (into (:affected-tabs a) (:affected-tabs b))})

(defn- single-mismatch
  ([index change policy reason message]
   (single-mismatch index change policy reason message [] nil))
  ([index change policy reason message affected-tabs]
   (single-mismatch index change policy reason message affected-tabs nil))
  ([index change policy reason message affected-tabs failed-rule-index]
   (let [kind (get change "kind")
         has-id? (contains? change "id")
         has-ref? (contains? change "ref")
         mismatch (cond-> {"scope" "change"
                           "index" index
                           "kind" kind}
                    has-id? (assoc "id" (get change "id"))
                    true (assoc "reason" reason "message" message)
                    (some? failed-rule-index) (assoc "failedRuleIndex" failed-rule-index))
         skipped (cond-> {"index" index
                          "kind" kind}
                   has-id? (assoc "id" (get change "id"))
                   has-ref? (assoc "ref" (get change "ref"))
                   true (assoc "reason" reason "message" message)
                   (some? failed-rule-index) (assoc "failedRuleIndex" failed-rule-index))]
     (assoc empty-draft
            :mismatches [{:policy policy
                          :mismatch mismatch
                          :skipped skipped}]
            :affected-tabs affected-tabs))))

(defn- check-when [state index change policy context]
  (let [rules (get change "when")]
    (when (seq rules)
      (when-let [failed-at (first-failing-rule
                            rules
                            {"now" (get state "capturedAt")
                             "node" (:node context)
                             "window" (:window context)
                             "group" (:group context)
                             "tab" (:tab context)
                             "byId" (get state "byId")})]
        (let [tab (:tab context)
              grp-title (when tab (group-title-of state (get tab "groupId")))
              msg (str "when rule #" failed-at " evaluated to false")
              affected (if (nil? tab)
                         []
                         [(cond-> {"id" (get tab "id")
                                   "title" (get tab "title")
                                   "url" (get tab "url")}
                            (some? grp-title) (assoc "groupTitle" grp-title)
                            true (assoc "action" "skipped" "reason" msg))])]
          (single-mismatch index change policy "precondition-failed" msg affected failed-at))))))

(defn- open-tab-step [index slot win-handle spec-or-to include-index?]
  (cond-> {"kind" "open-tab"
           "changeIndex" index
           "slot" slot
           "window" win-handle
           "url" (get spec-or-to "url")}
    (and include-index? (contains? spec-or-to "index"))
    (assoc "index" (get spec-or-to "index"))

    (contains? spec-or-to "pinned")
    (assoc "pinned" (get spec-or-to "pinned"))

    (contains? spec-or-to "autoDiscardable")
    (assoc "autoDiscardable" (get spec-or-to "autoDiscardable"))

    (contains? spec-or-to "muted")
    (assoc "muted" (get spec-or-to "muted"))))

(defn- compile-tab-change [state index change mode policy]
  (let [force? (true? (get change "force"))]
    (if-not (contains? change "id")
      ;; Create tab
      (let [to (get change "to")
            has-win? (contains? to "windowId")
            win-handle (resolve-window-handle state has-win? (get to "windowId"))]
        (if (nil? win-handle)
          (single-mismatch index
                           change
                           policy
                           (if has-win? "gone" "no-window")
                           (if has-win?
                             (str "window " (get to "windowId") " does not exist")
                             "no normal browser window is open to hold the new tab"))
          (let [has-grp? (and (contains? to "groupId") (some? (get to "groupId")))
                grp-handle (when has-grp? (resolve-group-handle state (get to "groupId")))]
            (if (and has-grp? (nil? grp-handle))
              (single-mismatch index
                               change
                               policy
                               "gone"
                               (str "group " (get to "groupId") " does not exist"))
              (let [slot (str "c" index ".t0")
                    handle {"kind" "slot" "slot" slot}
                    url (get to "url")
                    discard? (true? (get to "discarded"))
                    main-steps (cond-> [(open-tab-step index slot win-handle to true)]
                                 (some? grp-handle)
                                 (conj {"kind" "group-tabs"
                                        "changeIndex" index
                                        "tabs" [handle]
                                        "group" grp-handle}))
                    discard-steps (if discard?
                                    [{"kind" "discard-tab"
                                      "changeIndex" index
                                      "tab" handle}]
                                    [])]
                (assoc empty-draft
                       :main-steps main-steps
                       :discard-steps discard-steps
                       :opened-for-load [{"changeIndex" index "tab" handle}]
                       :applied [(cond-> {"index" index "kind" "tab"}
                                   (contains? change "ref") (assoc "ref" (get change "ref"))
                                   true (assoc "detail" (if discard? "opened and discarded" "opened")))]
                       :affected-tabs [{"title" url
                                        "url" url
                                        "action" "opened"
                                        "transitions" [(str "→ " url)]}]))))))
      ;; Existing tab
      (let [id (get change "id")
            tab (get-in state ["byId" "tab" (str id)])]
        (if (nil? tab)
          (single-mismatch index change policy "gone" (str "tab " id " no longer exists"))
          (let [win (get-in state ["byId" "window" (str (get tab "windowId"))])
                grp (when (some? (get tab "groupId"))
                      (get-in state ["byId" "group" (str (get tab "groupId"))]))
                when-fail (check-when state index change policy
                                      {:node tab :window win :group grp :tab tab})]
            (cond
              (some? when-fail)
              when-fail

              (not (contains? change "to"))
              (assoc empty-draft
                     :unchanged [{"index" index "kind" "tab" "id" (get tab "id")}])

              (nil? (get change "to"))
              (if (and (not force?) (= "unsubmitted" (get tab "form")))
                (single-mismatch
                 index change policy "unsubmitted-form"
                 (str "tab " (get tab "id") " holds an unsubmitted form")
                 [(cond-> {"id" (get tab "id")
                           "title" (get tab "title")
                           "url" (get tab "url")}
                    (some? grp) (assoc "groupTitle" (get grp "title"))
                    true (assoc "action" "skipped" "reason" "unsubmitted form"))])
                (assoc empty-draft
                       :main-steps [{"kind" "close-tabs"
                                     "changeIndex" index
                                     "tabIds" [(get tab "id")]}]
                       :applied [{"index" index
                                  "kind" "tab"
                                  "id" (get tab "id")
                                  "detail" "closed"}]
                       :affected-tabs [(cond-> {"id" (get tab "id")
                                                "title" (get tab "title")
                                                "url" (get tab "url")}
                                         (some? grp) (assoc "groupTitle" (get grp "title"))
                                         true (assoc "action" "closed"
                                                     "transitions" [(str (get tab "url") " → closed")]))]))

              :else
              (let [raw-to (get change "to")
                    to (if (= mode "replace")
                         (merge proto/clearable-tab-defaults raw-to)
                         raw-to)
                    tab-id (get tab "id")
                    tab-handle {"kind" "id" "id" tab-id}
                    url-changing? (and (contains? to "url")
                                       (not= (get to "url") (get tab "url")))
                    wants-discard? (and (true? (get to "discarded"))
                                        (not (true? (get tab "discarded"))))]
                (cond
                  (and wants-discard? (true? (get tab "active")))
                  (single-mismatch
                   index change policy "active"
                   (str "tab " tab-id " is the active tab of window " (get tab "windowId") " and cannot be discarded")
                   [(cond-> {"id" tab-id
                             "title" (get tab "title")
                             "url" (get tab "url")}
                      (some? grp) (assoc "groupTitle" (get grp "title"))
                      true (assoc "action" "skipped" "reason" "active tab"))])

                  (and (or wants-discard? url-changing?)
                       (not force?)
                       (= "unsubmitted" (get tab "form")))
                  (single-mismatch
                   index change policy "unsubmitted-form"
                   (str "tab " tab-id " holds an unsubmitted form")
                   [(cond-> {"id" tab-id
                             "title" (get tab "title")
                             "url" (get tab "url")}
                      (some? grp) (assoc "groupTitle" (get grp "title"))
                      true (assoc "action" "skipped" "reason" "unsubmitted form"))])

                  :else
                  (let [pinned-changing? (and (contains? to "pinned")
                                              (not= (get to "pinned") (get tab "pinned")))
                        auto-changing? (and (contains? to "autoDiscardable")
                                            (not= (get to "autoDiscardable") (get tab "autoDiscardable")))
                        muted-changing? (and (contains? to "muted")
                                             (not= (get to "muted") (get tab "muted")))
                        update-props (cond-> (array-map)
                                       url-changing? (assoc "url" (get to "url"))
                                       pinned-changing? (assoc "pinned" (get to "pinned"))
                                       auto-changing? (assoc "autoDiscardable" (get to "autoDiscardable"))
                                       muted-changing? (assoc "muted" (get to "muted")))
                        t0 (cond-> []
                             url-changing? (conj (str "url: " (get tab "url") " → " (get to "url")))
                             pinned-changing? (conj (str "pinned: " (get tab "pinned") " → " (get to "pinned")))
                             auto-changing? (conj (str "autoDiscardable: " (get tab "autoDiscardable") " → " (get to "autoDiscardable")))
                             muted-changing? (conj (str "muted: " (get tab "muted") " → " (get to "muted"))))
                        s0 (if (seq update-props)
                             [{"kind" "update-tab"
                               "changeIndex" index
                               "tab" tab-handle
                               "properties" update-props}]
                             [])
                        has-win-to? (contains? to "windowId")
                        has-idx-to? (contains? to "index")
                        target-win (when has-win-to?
                                     (resolve-window-handle state true (get to "windowId")))]
                    (if (and has-win-to? (nil? target-win))
                      (single-mismatch index change policy "gone"
                                       (str "window " (get to "windowId") " does not exist"))
                      (let [win-changed? (and (some? target-win)
                                              (or (= "ref" (get target-win "kind"))
                                                  (not= (get target-win "id") (get tab "windowId"))))
                            idx-changed? (and has-idx-to?
                                              (not= (get to "index") (get tab "index")))
                            s1 (if (or win-changed? idx-changed?)
                                 (conj s0
                                       (cond-> {"kind" "move-tab"
                                                "changeIndex" index
                                                "tab" tab-handle}
                                         win-changed? (assoc "window" target-win)
                                         true (assoc "index" (if has-idx-to?
                                                               (get to "index")
                                                               (get tab "index")))))
                                 s0)
                            t1 (cond-> t0
                                 win-changed?
                                 (conj (str "windowId: " (get tab "windowId") " → "
                                            (if (= "ref" (get target-win "kind"))
                                              (get target-win "ref")
                                              (get target-win "id"))))
                                 idx-changed?
                                 (conj (str "index: " (get tab "index") " → " (get to "index"))))
                            has-grp-to? (contains? to "groupId")
                            grp-to (get to "groupId")
                            target-grp (when (and has-grp-to? (some? grp-to))
                                         (resolve-group-handle state grp-to))]
                        (if (and has-grp-to? (some? grp-to) (nil? target-grp))
                          (single-mismatch index change policy "gone"
                                           (str "group " grp-to " does not exist"))
                          (let [[s2 t2]
                                (cond
                                  (not has-grp-to?)
                                  [s1 t1]

                                  (nil? grp-to)
                                  (if (some? (get tab "groupId"))
                                    [(conj s1 {"kind" "ungroup-tabs"
                                               "changeIndex" index
                                               "tabs" [tab-handle]})
                                     (conj t1 (str "group: "
                                                   (if grp (get grp "title") (get tab "groupId"))
                                                   " → ungrouped"))]
                                    [s1 t1])

                                  (or (= "ref" (get target-grp "kind"))
                                      (not= (get target-grp "id") (get tab "groupId")))
                                  [(conj s1 {"kind" "group-tabs"
                                             "changeIndex" index
                                             "tabs" [tab-handle]
                                             "group" target-grp})
                                   (conj t1 (str "group: "
                                                 (if grp (get grp "title") "ungrouped")
                                                 " → "
                                                 (if (= "ref" (get target-grp "kind"))
                                                   (get target-grp "ref")
                                                   (or (get-in state ["byId" "group" (str (get target-grp "id")) "title"])
                                                       (get target-grp "id")))))]

                                  :else [s1 t1])
                                discard-steps (if wants-discard?
                                                [{"kind" "discard-tab"
                                                  "changeIndex" index
                                                  "tab" tab-handle}]
                                                [])
                                transitions (if wants-discard?
                                              (conj t2 "discarded: false → true")
                                              t2)]
                            (if (and (empty? s2) (empty? discard-steps))
                              (assoc empty-draft
                                     :unchanged [{"index" index "kind" "tab" "id" tab-id}]
                                     :affected-tabs [(cond-> {"id" tab-id
                                                              "title" (get tab "title")
                                                              "url" (get tab "url")}
                                                       (some? grp) (assoc "groupTitle" (get grp "title"))
                                                       true (assoc "action" "unchanged"))])
                              (let [only-kind (when (= 1 (count s2))
                                                (get (first s2) "kind"))
                                    primary-action (cond
                                                     (and wants-discard? (empty? s2)) "discarded"
                                                     (= only-kind "ungroup-tabs") "ungrouped"
                                                     (= only-kind "group-tabs") "grouped"
                                                     (= only-kind "move-tab") "moved"
                                                     :else "updated")]
                                (assoc empty-draft
                                       :main-steps s2
                                       :discard-steps discard-steps
                                       :applied [{"index" index
                                                  "kind" "tab"
                                                  "id" tab-id
                                                  "detail" (str/join "; " transitions)}]
                                       :affected-tabs [(cond-> {"id" tab-id
                                                                "title" (get tab "title")
                                                                "url" (get tab "url")}
                                                         (some? grp) (assoc "groupTitle" (get grp "title"))
                                                         true (assoc "action" primary-action
                                                                     "transitions" transitions))])))))))))))))))))

(defn- compile-group-change [state index change mode policy]
  (let [force? (true? (get change "force"))]
    (if-not (contains? change "id")
      ;; Create group
      (let [to (get change "to")
            specs (vec (get to "tabs"))
            has-win? (contains? to "windowId")
            explicit-win (when has-win?
                           (resolve-window-handle state true (get to "windowId")))]
        (if (and has-win? (nil? explicit-win))
          (single-mismatch index change policy "gone"
                           (str "window " (get to "windowId") " does not exist"))
          (let [existing-win (or explicit-win
                                 (when-let [wid (get state "lastFocusedWindowId")]
                                   {"kind" "id" "id" wid}))]
            (if (and (nil? existing-win) (not (true? (get to "createWindow"))))
              (single-mismatch index change policy "no-window"
                               "no normal browser window can hold the new group and createWindow is not true")
              (let [first-spec (nth specs 0)
                    first-slot (str "c" index ".t0")
                    first-handle {"kind" "slot" "slot" first-slot}
                    win-ref (str "$__win_" index)
                    win-handle (or existing-win {"kind" "ref" "ref" win-ref})
                    open-first (if (nil? existing-win)
                                 {"kind" "create-window"
                                  "changeIndex" index
                                  "ref" win-ref
                                  "slot" first-slot
                                  "url" (get first-spec "url")}
                                 (open-tab-step index first-slot existing-win first-spec false))
                    rest-specs (subvec specs 1)
                    rest-entries (vec
                                  (map-indexed
                                   (fn [offset spec]
                                     (let [slot (str "c" index ".t" (inc offset))
                                           handle {"kind" "slot" "slot" slot}]
                                       {:spec spec
                                        :handle handle
                                        :step (open-tab-step index slot win-handle spec false)}))
                                   rest-specs))
                    all-handles (into [first-handle] (map :handle) rest-entries)
                    has-title? (contains? to "title")
                    raw-title (get to "title")
                    title (when has-title?
                            (if (nil? raw-title) "" raw-title))
                    group-step (cond-> {"kind" "group-tabs"
                                        "changeIndex" index}
                                 (contains? change "ref") (assoc "ref" (get change "ref"))
                                 true (assoc "tabs" all-handles
                                             "createInWindow" win-handle)
                                 has-title? (assoc "title" title)
                                 (contains? to "color") (assoc "color" (get to "color"))
                                 (contains? to "collapsed") (assoc "collapsed" (get to "collapsed")))
                    discard-steps (into (if (and (true? (get first-spec "discarded"))
                                                 (some? existing-win))
                                          [{"kind" "discard-tab"
                                            "changeIndex" index
                                            "tab" first-handle}]
                                          [])
                                        (keep (fn [{:keys [spec handle]}]
                                                (when (true? (get spec "discarded"))
                                                  {"kind" "discard-tab"
                                                   "changeIndex" index
                                                   "tab" handle})))
                                        rest-entries)]
                (assoc empty-draft
                       :main-steps (conj (into [open-first] (map :step) rest-entries) group-step)
                       :discard-steps discard-steps
                       :opened-for-load (mapv (fn [h] {"changeIndex" index "tab" h}) all-handles)
                       :applied [(cond-> {"index" index "kind" "group"}
                                   (contains? change "ref") (assoc "ref" (get change "ref"))
                                   true (assoc "detail"
                                               (str "created group "
                                                    (json/write-json (or title ""))
                                                    " with " (count specs) " tab(s)")))]
                       :affected-tabs (mapv (fn [spec]
                                              (let [u (get spec "url")]
                                                (cond-> {"title" u "url" u}
                                                  has-title? (assoc "groupTitle" title)
                                                  true (assoc "action" "opened"
                                                              "transitions" [(str "→ " u)]))))
                                            specs)))))))
      ;; Existing group
      (let [id (get change "id")
            group (get-in state ["byId" "group" (str id)])]
        (if (nil? group)
          (single-mismatch index change policy "gone" (str "group " id " no longer exists"))
          (let [win (get-in state ["byId" "window" (str (get group "windowId"))])
                when-fail (check-when state index change policy
                                      {:node group :window win :group group :tab nil})]
            (cond
              (some? when-fail)
              when-fail

              (not (contains? change "to"))
              (assoc empty-draft
                     :unchanged [{"index" index "kind" "group" "id" (get group "id")}])

              (nil? (get change "to"))
              (let [gtabs (get group "tabs")
                    gtitle (get group "title")
                    kept (if force?
                           []
                           (filterv #(= "unsubmitted" (get % "form")) gtabs))
                    kept-ids (into #{} (map #(get % "id")) kept)
                    closing (remove #(contains? kept-ids (get % "id")) gtabs)
                    closing-v (vec closing)]
                (if (and (seq kept) (= policy "abort"))
                  (single-mismatch
                   index change policy "unsubmitted-form"
                   (str (count kept) " tab(s) in group " (json/write-json gtitle) " hold unsubmitted forms")
                   (mapv (fn [t]
                           {"id" (get t "id")
                            "title" (get t "title")
                            "url" (get t "url")
                            "groupTitle" gtitle
                            "action" "skipped"
                            "reason" "unsubmitted form"})
                         kept))
                  (let [affected (into (mapv (fn [t]
                                               {"id" (get t "id")
                                                "title" (get t "title")
                                                "url" (get t "url")
                                                "groupTitle" gtitle
                                                "action" "closed"
                                                "transitions" [(str (get t "url") " → closed")]})
                                             closing-v)
                                       (map (fn [t]
                                              {"id" (get t "id")
                                               "title" (get t "title")
                                               "url" (get t "url")
                                               "groupTitle" gtitle
                                               "action" "skipped"
                                               "reason" "unsubmitted form"}))
                                       kept)]
                    (if (and (empty? closing-v) (seq kept))
                      (single-mismatch
                       index change policy "unsubmitted-form"
                       (str "all " (count kept) " tab(s) in group " (json/write-json gtitle) " hold unsubmitted forms")
                       affected)
                      (assoc empty-draft
                             :main-steps (if (seq closing-v)
                                           [{"kind" "close-tabs"
                                             "changeIndex" index
                                             "tabIds" (mapv #(get % "id") closing-v)}]
                                           [])
                             :applied [{"index" index
                                        "kind" "group"
                                        "id" (get group "id")
                                        "detail" (str "closed " (count closing-v) " tab(s)"
                                                      (if (seq kept)
                                                        (str ", kept " (count kept) " with unsubmitted forms")
                                                        ""))}]
                             :affected-tabs affected)))))

              :else
              (let [raw-to (get change "to")
                    cur-title (get group "title")
                    cur-color (get group "color")
                    cur-collapsed (get group "collapsed")
                    desired-title (cond
                                    (and (contains? raw-to "title") (nil? (get raw-to "title"))) ""
                                    (contains? raw-to "title") (get raw-to "title")
                                    (= mode "replace") (get proto/clearable-group-defaults "title")
                                    :else cur-title)
                    desired-color (cond
                                    (contains? raw-to "color") (get raw-to "color")
                                    (= mode "replace") (get proto/clearable-group-defaults "color")
                                    :else cur-color)
                    desired-collapsed (cond
                                        (contains? raw-to "collapsed") (get raw-to "collapsed")
                                        (= mode "replace") (get proto/clearable-group-defaults "collapsed")
                                        :else cur-collapsed)
                    has-desired-tabs? (or (contains? raw-to "tabs") (= mode "replace"))
                    desired-tabs (when has-desired-tabs?
                                   (vec (if (contains? raw-to "tabs")
                                          (get raw-to "tabs")
                                          (get proto/clearable-group-defaults "tabs"))))
                    grp-id (get group "id")
                    grp-handle {"kind" "id" "id" grp-id}
                    title-changed? (not= desired-title cur-title)
                    color-changed? (not= desired-color cur-color)
                    collapsed-changed? (not= desired-collapsed cur-collapsed)
                    meta-changed? (or title-changed? color-changed? collapsed-changed?)
                    meta-steps (if meta-changed?
                                 [(cond-> {"kind" "update-group"
                                           "changeIndex" index
                                           "group" grp-handle}
                                    title-changed? (assoc "title" desired-title)
                                    color-changed? (assoc "color" desired-color)
                                    collapsed-changed? (assoc "collapsed" desired-collapsed))]
                                 [])
                    meta-details (cond-> []
                                   title-changed?
                                   (conj (str "title: " (json/write-json cur-title) " → " (json/write-json desired-title)))
                                   color-changed?
                                   (conj (str "color: " cur-color " → " desired-color))
                                   collapsed-changed?
                                   (conj (str "collapsed: " cur-collapsed " → " desired-collapsed)))
                    gtabs (vec (get group "tabs"))
                    already-matches? (or (not has-desired-tabs?)
                                         (and (= (count gtabs) (count desired-tabs))
                                              (every? true? (map tab-matches-spec? gtabs desired-tabs))))]
                (if already-matches?
                  (if (empty? meta-steps)
                    (assoc empty-draft
                           :unchanged [{"index" index "kind" "group" "id" grp-id}])
                    (assoc empty-draft
                           :main-steps meta-steps
                           :applied [{"index" index
                                      "kind" "group"
                                      "id" grp-id
                                      "detail" (str/join "; " meta-details)}]))
                  (let [kept (if force?
                               []
                               (filterv #(= "unsubmitted" (get % "form")) gtabs))
                        kept-ids (into #{} (map #(get % "id")) kept)
                        leaving (vec (remove #(contains? kept-ids (get % "id")) gtabs))]
                    (if (and (seq kept) (= policy "abort"))
                      (single-mismatch
                       index change policy "unsubmitted-form"
                       (str (count kept) " tab(s) in group " (json/write-json cur-title) " hold unsubmitted forms")
                       (mapv (fn [t]
                               {"id" (get t "id")
                                "title" (get t "title")
                                "url" (get t "url")
                                "groupTitle" cur-title
                                "action" "skipped"
                                "reason" "unsubmitted form"})
                             kept))
                      (let [keeper (when (and (empty? kept) (seq desired-tabs))
                                     (peek leaving))
                            close-before (if (some? keeper)
                                           (subvec leaving 0 (dec (count leaving)))
                                           leaving)
                            win-handle {"kind" "id" "id" (get group "windowId")}
                            open-entries (vec
                                          (map-indexed
                                           (fn [offset spec]
                                             (let [slot (str "c" index ".t" offset)
                                                   handle {"kind" "slot" "slot" slot}
                                                   u (get spec "url")]
                                               {:spec spec
                                                :handle handle
                                                :open-step (open-tab-step index slot win-handle spec false)
                                                :load-entry {"changeIndex" index "tab" handle}
                                                :discard-step (when (true? (get spec "discarded"))
                                                                {"kind" "discard-tab"
                                                                 "changeIndex" index
                                                                 "tab" handle})
                                                :affected {"title" u
                                                           "url" u
                                                           "groupTitle" desired-title
                                                           "action" "opened"
                                                           "transitions" [(str "→ " u)]}}))
                                           desired-tabs))
                            opened-handles (mapv :handle open-entries)
                            main-steps (cond-> meta-steps
                                         (seq close-before)
                                         (conj {"kind" "close-tabs"
                                                "changeIndex" index
                                                "tabIds" (mapv #(get % "id") close-before)})

                                         true
                                         (into (map :open-step) open-entries)

                                         (seq opened-handles)
                                         (conj {"kind" "group-tabs"
                                                "changeIndex" index
                                                "tabs" opened-handles
                                                "group" grp-handle})

                                         (some? keeper)
                                         (conj {"kind" "close-tabs"
                                                "changeIndex" index
                                                "tabIds" [(get keeper "id")]})

                                         (and desired-collapsed (seq opened-handles))
                                         (conj {"kind" "update-group"
                                                "changeIndex" index
                                                "group" grp-handle
                                                "collapsed" true}))
                            discard-steps (into [] (keep :discard-step) open-entries)
                            opened-for-load (mapv :load-entry open-entries)
                            affected-tabs (-> (mapv :affected open-entries)
                                              (into (map (fn [t]
                                                           {"id" (get t "id")
                                                            "title" (get t "title")
                                                            "url" (get t "url")
                                                            "groupTitle" cur-title
                                                            "action" "closed"
                                                            "transitions" [(str (get t "url") " → closed")]}))
                                                    leaving)
                                              (into (map (fn [t]
                                                           {"id" (get t "id")
                                                            "title" (get t "title")
                                                            "url" (get t "url")
                                                            "groupTitle" cur-title
                                                            "action" "skipped"
                                                            "reason" "unsubmitted form"}))
                                                    kept))
                            details (conj meta-details
                                          (str "opened " (count desired-tabs)
                                               ", closed " (count leaving)
                                               (if (seq kept)
                                                 (str ", kept " (count kept))
                                                 "")))]
                        (if (and (empty? main-steps) (empty? discard-steps))
                          (assoc empty-draft
                                 :unchanged [{"index" index
                                              "kind" "group"
                                              "id" grp-id}])
                          (assoc empty-draft
                                 :main-steps main-steps
                                 :discard-steps discard-steps
                                 :opened-for-load opened-for-load
                                 :applied [{"index" index
                                            "kind" "group"
                                            "id" grp-id
                                            "detail" (str/join "; " details)}]
                                 :affected-tabs affected-tabs))))))))))))))

(defn- compile-window-change [state index change policy]
  (let [force? (true? (get change "force"))]
    (if-not (contains? change "id")
      ;; Create window
      (let [to (get change "to")
            specs (vec (if (contains? to "tabs")
                         (get to "tabs")
                         [{"url" (get to "url")}]))
            first-spec (nth specs 0)
            first-slot (str "c" index ".t0")
            first-handle {"kind" "slot" "slot" first-slot}
            win-ref (or (get change "ref") (str "$__win_" index))
            win-handle {"kind" "ref" "ref" win-ref}
            rest-specs (subvec specs 1)
            main-steps (into [{"kind" "create-window"
                               "changeIndex" index
                               "ref" win-ref
                               "slot" first-slot
                               "url" (get first-spec "url")}]
                             (map-indexed
                              (fn [offset spec]
                                (open-tab-step index (str "c" index ".t" (inc offset)) win-handle spec false)))
                             rest-specs)
            all-handles (into [first-handle]
                              (map-indexed
                               (fn [offset _]
                                 {"kind" "slot" "slot" (str "c" index ".t" (inc offset))}))
                              rest-specs)
            discard-steps (into []
                                (keep-indexed
                                 (fn [offset spec]
                                   (when (true? (get spec "discarded"))
                                     {"kind" "discard-tab"
                                      "changeIndex" index
                                      "tab" {"kind" "slot"
                                             "slot" (str "c" index ".t" (inc offset))}})))
                                rest-specs)]
        (assoc empty-draft
               :main-steps main-steps
               :discard-steps discard-steps
               :opened-for-load (mapv (fn [h] {"changeIndex" index "tab" h}) all-handles)
               :applied [(cond-> {"index" index "kind" "window"}
                           (contains? change "ref") (assoc "ref" (get change "ref"))
                           true (assoc "detail" (str "created unfocused window with " (count specs) " tab(s)")))]
               :affected-tabs (mapv (fn [spec]
                                      (let [u (get spec "url")]
                                        {"title" u
                                         "url" u
                                         "action" "opened"
                                         "transitions" [(str "→ " u)]}))
                                    specs)))
      ;; Existing window
      (let [id (get change "id")
            win (get-in state ["byId" "window" (str id)])]
        (if (nil? win)
          (single-mismatch index change policy "gone" (str "window " id " no longer exists"))
          (let [when-fail (check-when state index change policy
                                      {:node win :window win :group nil :tab nil})]
            (cond
              (some? when-fail)
              when-fail

              (not (contains? change "to"))
              (assoc empty-draft
                     :unchanged [{"index" index "kind" "window" "id" (get win "id")}])

              :else
              (let [all-tabs (vec (mapcat (fn [item]
                                            (if (= "group" (get item "kind"))
                                              (get item "tabs")
                                              [item]))
                                          (get win "items")))
                    kept (if force?
                           []
                           (filterv #(= "unsubmitted" (get % "form")) all-tabs))
                    kept-ids (into #{} (map #(get % "id")) kept)
                    closing (vec (remove #(contains? kept-ids (get % "id")) all-tabs))
                    win-id (get win "id")]
                (cond
                  (and (seq kept) (= policy "abort"))
                  (single-mismatch
                   index change policy "unsubmitted-form"
                   (str (count kept) " tab(s) in window " win-id " hold unsubmitted forms")
                   (mapv (fn [t]
                           {"id" (get t "id")
                            "title" (get t "title")
                            "url" (get t "url")
                            "action" "skipped"
                            "reason" "unsubmitted form"})
                         kept))

                  (empty? closing)
                  (single-mismatch
                   index change policy "unsubmitted-form"
                   (str "all tabs in window " win-id " hold unsubmitted forms")
                   (mapv (fn [t]
                           {"id" (get t "id")
                            "title" (get t "title")
                            "url" (get t "url")
                            "action" "skipped"
                            "reason" "unsubmitted form"})
                         kept))

                  :else
                  (assoc empty-draft
                         :main-steps [{"kind" "close-tabs"
                                       "changeIndex" index
                                       "tabIds" (mapv #(get % "id") closing)}]
                         :applied [{"index" index
                                    "kind" "window"
                                    "id" win-id
                                    "detail" (str "closed " (count closing) " tab(s)"
                                                  (if (seq kept)
                                                    (str ", kept " (count kept) " with unsubmitted forms")
                                                    ""))}]
                         :affected-tabs (into (mapv (fn [t]
                                                      {"id" (get t "id")
                                                       "title" (get t "title")
                                                       "url" (get t "url")
                                                       "action" "closed"
                                                       "transitions" [(str (get t "url") " → closed")]})
                                                    closing)
                                              (map (fn [t]
                                                     {"id" (get t "id")
                                                      "title" (get t "title")
                                                      "url" (get t "url")
                                                      "action" "skipped"
                                                      "reason" "unsubmitted form"}))
                                              kept)))))))))))

(defn compile-apply
  "Purely compiles `request` against observed `state`.
  Evaluates all `require` rules, per-change `when` rules, Chrome constraints,
  and unsubmitted-form checks before producing any steps; orders all
  `discard-tab` steps strictly last."
  [state request file-access-allowed?]
  (if (and (apply-needs-file-access request) (not file-access-allowed?))
    {"kind" "aborted"
     "failure" (proto/failure
                "invalid-request"
                "request contains a file:// URL, and the extension's \"Allow access to file URLs\" setting is off")
     "affectedTabs" []}
    (let [req-data {"now" (get state "capturedAt")
                    "windows" (get state "windows")
                    "byId" (get state "byId")}
          require-mismatches
          (into []
                (keep-indexed
                 (fn [rule-idx rule]
                   (when-not (jl/eval-boolean rule req-data)
                     {"scope" "require"
                      "index" rule-idx
                      "reason" "precondition-failed"
                      "message" (str "require rule #" rule-idx " evaluated to false")
                      "failedRuleIndex" rule-idx})))
                (get request "require" []))
          batch-mode (get request "mode" "patch")
          batch-policy (get request "onMismatch" "skip")
          changes (vec (get request "changes" []))
          combined
          (reduce-kv
           (fn [acc idx change]
             (let [mode (get change "mode" batch-mode)
                   policy (get change "onMismatch" batch-policy)
                   draft (case (get change "kind")
                           "tab" (compile-tab-change state idx change mode policy)
                           "group" (compile-group-change state idx change mode policy)
                           "window" (compile-window-change state idx change policy))]
               (merge-drafts acc draft)))
           empty-draft
           changes)
          abort-mismatches
          (into require-mismatches
                (comp (filter #(= "abort" (:policy %)))
                      (map :mismatch))
                (:mismatches combined))]
      (if (seq abort-mismatches)
        {"kind" "aborted"
         "failure" (proto/failure
                    "precondition-failed"
                    (str (count abort-mismatches)
                         " precondition"
                         (if (= 1 (count abort-mismatches)) "" "s")
                         " failed; aborted with zero mutations")
                    abort-mismatches)
         "affectedTabs" (:affected-tabs combined)}
        (let [skipped (mapv :skipped (:mismatches combined))]
          (if (true? (get request "dryRun"))
            {"kind" "dry-run"
             "response" {"protocol" proto/protocol-version
                         "ok" true
                         "command" "apply"
                         "dryRun" true
                         "applied" (:applied combined)
                         "unchanged" (:unchanged combined)
                         "skipped" skipped
                         "failed" []
                         "loading" 0}
             "affectedTabs" (:affected-tabs combined)}
            (let [load-steps (if (and (true? (get request "waitForLoad"))
                                      (seq (:opened-for-load combined)))
                               [{"kind" "wait-for-load"
                                 "tabs" (:opened-for-load combined)
                                 "timeoutMs" steps/load-timeout-ms}]
                               [])]
              {"kind" "execute"
               "steps" (-> (:main-steps combined)
                           (into load-steps)
                           (into (:discard-steps combined)))
               "plannedApplied" (:applied combined)
               "unchanged" (:unchanged combined)
               "skipped" skipped
               "affectedTabs" (:affected-tabs combined)})))))))
