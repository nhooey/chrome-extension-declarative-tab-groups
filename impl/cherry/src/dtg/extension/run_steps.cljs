(ns dtg.extension.run-steps
  "Thin effectful step interpreter over `narrow-tab-strip`: executes pure steps
  emitted by `dtg.compile-apply/compile-apply` with drag-refusal retry,
  cooperative `AbortSignal` deadline enforcement, symbolic `ref` tracking, and
  per-change mid-flight drift recovery."
  (:require [clojure.string :as str]
            [dtg.extension.narrow-tab-strip :as tab-strip]
            [dtg.protocol :as proto]))

(def drag-retry-ms 5000)
(def drag-retry-interval-ms 100)
(def load-poll-ms 250)

(def ^:private drag-refusal-prefix "Tabs cannot be edited right now")
(def ^:private gone-pattern #"(?i)No (tab|group|window) with id:")

(defn drag-refusal? [message]
  (and (string? message)
       (str/starts-with? message drag-refusal-prefix)))

(defn- gone-error? [message]
  (and (string? message)
       (boolean (re-find gone-pattern message))))

(defn- internal [message]
  (proto/failure "internal" message))

(def ^:private abandoned-failure
  (internal "the request passed its deadline, so its run stopped"))

(defn- attempt [edge started call-fn]
  (if (tab-strip/abandoned? edge)
    (js/Promise.resolve (proto/fail abandoned-failure))
    (try
      (-> (call-fn)
          (.then
           (fn [val] (proto/succeed val))
           (fn [err]
             (let [msg (tab-strip/message-of err)]
               (cond
                 (not (drag-refusal? msg))
                 (proto/fail (internal (str "Chrome refused a change: " msg)))

                 (>= (- ((:now (:clock edge))) started) drag-retry-ms)
                 (proto/fail
                  (proto/failure
                   "busy"
                   (str "Chrome refused to change the tab strip for "
                        (/ drag-retry-ms 1000)
                        " seconds, as it does while a tab is being dragged")))

                 :else
                 (.then ((:sleep (:clock edge)) drag-retry-interval-ms)
                        (fn [_] (attempt edge started call-fn))))))))
      (catch :default err
        (let [msg (tab-strip/message-of err)]
          (js/Promise.resolve
           (proto/fail (internal (str "Chrome refused a change: " msg)))))))))

(def ^:private initial-runtime
  {:refs {}
   :slots {}
   :created-ids {}
   :new-ids {}
   :mid-flight-skipped {}
   :mid-flight-failed {}
   :loading 0})

(defn- resolve-window [rt handle]
  (if (= "id" (get handle "kind"))
    (proto/succeed (get handle "id"))
    (let [r (get handle "ref")]
      (if-let [id (get (:refs rt) r)]
        (proto/succeed id)
        (proto/fail (internal (str "symbolic window ref " r " was not created")))))))

(defn- resolve-group [rt handle]
  (if (= "id" (get handle "kind"))
    (proto/succeed (get handle "id"))
    (let [r (get handle "ref")]
      (if-let [id (get (:refs rt) r)]
        (proto/succeed id)
        (proto/fail (internal (str "symbolic group ref " r " was not created")))))))

(defn- resolve-tab [rt handle]
  (if (= "id" (get handle "kind"))
    (proto/succeed (get handle "id"))
    (let [s (get handle "slot")]
      (if-let [id (get (:slots rt) s)]
        (proto/succeed id)
        (proto/fail (internal (str "opened tab slot " s " was not created")))))))

(defn- tab-exists? [edge tab-id]
  (-> (tab-strip/get-tab (:tab-strip edge) tab-id)
      (.then (fn [_] true) (fn [_] false))))

(defn- close-each [edge call-fn tab-ids]
  (if (empty? tab-ids)
    (js/Promise.resolve (proto/succeed nil))
    (if (tab-strip/abandoned? edge)
      (js/Promise.resolve (proto/fail abandoned-failure))
      (let [tid (first tab-ids)
            more (rest tab-ids)]
        (.then (tab-exists? edge tid)
               (fn [present?]
                 (if-not present?
                   (close-each edge call-fn more)
                   (.then (call-fn #(tab-strip/remove-tabs (:tab-strip edge) [tid]))
                          (fn [closed]
                            (if (get closed "ok")
                              (close-each edge call-fn more)
                              (if (tab-strip/abandoned? edge)
                                closed
                                (.then (tab-exists? edge tid)
                                       (fn [still-there?]
                                         (if still-there?
                                           closed
                                           (close-each edge call-fn more)))))))))))))))

(defn- still-loading [edge tab-ids]
  (-> (js/Promise.all
       (into-array
        (map (fn [tid]
               (-> (tab-strip/get-tab (:tab-strip edge) tid)
                   (.then (fn [t] (not= "complete" (get t "status")))
                          (fn [_] false))))
             tab-ids)))
      (.then (fn [flags-arr]
               (let [flags (vec (seq flags-arr))]
                 (vec (keep-indexed (fn [idx tid]
                                      (when (true? (nth flags idx false))
                                        tid))
                                    tab-ids)))))))

(defn- wait-for-tabs [edge tab-ids deadline]
  (if (or (empty? tab-ids) (tab-strip/abandoned? edge))
    (js/Promise.resolve (count tab-ids))
    (.then (still-loading edge tab-ids)
           (fn [remaining]
             (cond
               (empty? remaining)
               0

               (>= ((:now (:clock edge))) deadline)
               (count remaining)

               :else
               (let [pause (min load-poll-ms (- deadline ((:now (:clock edge)))))]
                 (.then ((:sleep (:clock edge)) pause)
                        (fn [_] (wait-for-tabs edge remaining deadline)))))))))

(defn- record-step-error [rt change-idx planned-by-idx failure-resp]
  (let [planned (get planned-by-idx change-idx)
        kind (or (get planned "kind") "tab")
        msg (get-in failure-resp ["error" "message"])
        code (get-in failure-resp ["error" "code"])]
    (if (gone-error? msg)
      (assoc-in rt [:mid-flight-skipped change-idx]
                (cond-> {"index" change-idx "kind" kind}
                  (contains? planned "id") (assoc "id" (get planned "id"))
                  (contains? planned "ref") (assoc "ref" (get planned "ref"))
                  true (assoc "reason" "gone" "message" msg)))
      (assoc-in rt [:mid-flight-failed change-idx]
                (cond-> {"index" change-idx "kind" kind}
                  (contains? planned "id") (assoc "id" (get planned "id"))
                  (contains? planned "ref") (assoc "ref" (get planned "ref"))
                  true (assoc "code" code "message" msg))))))

(defn- run-one-step [edge step rt planned-by-idx]
  (if (tab-strip/abandoned? edge)
    (js/Promise.resolve rt)
    (let [kind (get step "kind")
          change-idx (get step "changeIndex")
          started ((:now (:clock edge)))
          strip (:tab-strip edge)
          call-fn (fn [f] (attempt edge started f))]
      (if (and (not= kind "wait-for-load")
               (or (contains? (:mid-flight-failed rt) change-idx)
                   (contains? (:mid-flight-skipped rt) change-idx)))
        (js/Promise.resolve rt)
        (case kind
          "create-window"
          (.then (call-fn #(tab-strip/create-window
                            strip
                            {"url" (get step "url") "focused" false}))
                 (fn [res]
                   (if-not (get res "ok")
                     (record-step-error rt change-idx planned-by-idx (get res "error"))
                     (let [win (get res "value")
                           win-id (get win "id")
                           tab-id (get-in win ["tabs" 0 "id"])]
                       (if (or (nil? win-id) (nil? tab-id))
                         (record-step-error
                          rt change-idx planned-by-idx
                          (internal "Chrome created a window without an ID or initial tab"))
                         (cond-> rt
                           (contains? step "ref")
                           (assoc-in [:refs (get step "ref")] win-id)

                           true
                           (assoc-in [:slots (get step "slot")] tab-id)

                           (not (contains? (:created-ids rt) change-idx))
                           (assoc-in [:created-ids change-idx] win-id)))))))

          "open-tab"
          (let [wres (resolve-window rt (get step "window"))]
            (if-not (get wres "ok")
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get wres "error")))
              (let [create-props (cond-> {"windowId" (get wres "value")
                                          "url" (get step "url")}
                                   (contains? step "index")
                                   (assoc "index" (get step "index"))
                                   (contains? step "pinned")
                                   (assoc "pinned" (get step "pinned")))]
                (.then (call-fn #(tab-strip/create-tab strip create-props))
                       (fn [cres]
                         (if-not (get cres "ok")
                           (record-step-error rt change-idx planned-by-idx (get cres "error"))
                           (let [tab-id (get-in cres ["value" "id"])]
                             (if (nil? tab-id)
                               (record-step-error
                                rt change-idx planned-by-idx
                                (internal "Chrome created a tab without an id"))
                               (let [post-props (cond-> {}
                                                  (contains? step "autoDiscardable")
                                                  (assoc "autoDiscardable" (get step "autoDiscardable"))
                                                  (contains? step "muted")
                                                  (assoc "muted" (get step "muted")))
                                     finish (fn []
                                              (cond-> (assoc-in rt [:slots (get step "slot")] tab-id)
                                                (not (contains? (:created-ids rt) change-idx))
                                                (assoc-in [:created-ids change-idx] tab-id)))]
                                 (if (empty? post-props)
                                   (finish)
                                   (.then (call-fn #(tab-strip/update-tab strip tab-id post-props))
                                          (fn [ures]
                                            (if (get ures "ok")
                                              (finish)
                                              (record-step-error
                                               rt change-idx planned-by-idx (get ures "error")))))))))))))))

          "update-tab"
          (let [tres (resolve-tab rt (get step "tab"))]
            (if-not (get tres "ok")
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get tres "error")))
              (.then (call-fn #(tab-strip/update-tab
                                strip (get tres "value") (get step "properties")))
                     (fn [ures]
                       (if (get ures "ok")
                         rt
                         (record-step-error rt change-idx planned-by-idx (get ures "error")))))))

          "move-tab"
          (let [tres (resolve-tab rt (get step "tab"))]
            (if-not (get tres "ok")
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get tres "error")))
              (let [wres (if (contains? step "window")
                           (resolve-window rt (get step "window"))
                           (proto/succeed nil))]
                (if-not (get wres "ok")
                  (js/Promise.resolve
                   (record-step-error rt change-idx planned-by-idx (get wres "error")))
                  (let [move-props (cond-> {"index" (get step "index")}
                                     (some? (get wres "value"))
                                     (assoc "windowId" (get wres "value")))]
                    (.then (call-fn #(tab-strip/move-tab strip (get tres "value") move-props))
                           (fn [mres]
                             (if (get mres "ok")
                               rt
                               (record-step-error rt change-idx planned-by-idx (get mres "error"))))))))))

          "group-tabs"
          (let [resolved (mapv #(resolve-tab rt %) (get step "tabs"))
                bad (first (remove #(get % "ok") resolved))]
            (if (some? bad)
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get bad "error")))
              (let [tab-ids (mapv #(get % "value") resolved)]
                (if (empty? tab-ids)
                  (js/Promise.resolve rt)
                  (let [group-p
                        (if (contains? step "group")
                          (let [gres (resolve-group rt (get step "group"))]
                            (if-not (get gres "ok")
                              (js/Promise.resolve gres)
                              (call-fn #(tab-strip/group-tabs
                                         strip
                                         {"tabIds" tab-ids "groupId" (get gres "value")}))))
                          (let [wres (resolve-window rt (get step "createInWindow"))]
                            (if-not (get wres "ok")
                              (js/Promise.resolve wres)
                              (call-fn #(tab-strip/group-tabs
                                         strip
                                         {"tabIds" tab-ids
                                          "createProperties" {"windowId" (get wres "value")}})))))]
                    (.then group-p
                           (fn [gres]
                             (if-not (get gres "ok")
                               (record-step-error rt change-idx planned-by-idx (get gres "error"))
                               (let [group-id (get gres "value")
                                     meta-props (cond-> {}
                                                  (contains? step "title")
                                                  (assoc "title" (get step "title"))
                                                  (contains? step "color")
                                                  (assoc "color" (get step "color"))
                                                  (contains? step "collapsed")
                                                  (assoc "collapsed" (get step "collapsed")))
                                     finish (fn []
                                              (cond-> rt
                                                (contains? step "ref")
                                                (assoc-in [:refs (get step "ref")] group-id)
                                                (contains? step "createInWindow")
                                                (assoc-in [:created-ids change-idx] group-id)))]
                                 (if (empty? meta-props)
                                   (finish)
                                   (.then (call-fn #(tab-strip/update-group strip group-id meta-props))
                                          (fn [ures]
                                            (if (get ures "ok")
                                              (finish)
                                              (record-step-error
                                               rt change-idx planned-by-idx (get ures "error")))))))))))))))

          "ungroup-tabs"
          (let [resolved (mapv #(resolve-tab rt %) (get step "tabs"))
                bad (first (remove #(get % "ok") resolved))]
            (if (some? bad)
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get bad "error")))
              (let [tab-ids (mapv #(get % "value") resolved)]
                (if (empty? tab-ids)
                  (js/Promise.resolve rt)
                  (.then (call-fn #(tab-strip/ungroup-tabs strip tab-ids))
                         (fn [ures]
                           (if (get ures "ok")
                             rt
                             (record-step-error rt change-idx planned-by-idx (get ures "error")))))))))

          "update-group"
          (let [gres (resolve-group rt (get step "group"))]
            (if-not (get gres "ok")
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get gres "error")))
              (let [props (cond-> {}
                            (contains? step "title") (assoc "title" (get step "title"))
                            (contains? step "color") (assoc "color" (get step "color"))
                            (contains? step "collapsed") (assoc "collapsed" (get step "collapsed")))]
                (.then (call-fn #(tab-strip/update-group strip (get gres "value") props))
                       (fn [ures]
                         (if (get ures "ok")
                           rt
                           (record-step-error rt change-idx planned-by-idx (get ures "error"))))))))

          "close-tabs"
          (let [tab-ids (vec (get step "tabIds"))]
            (.then (call-fn #(tab-strip/remove-tabs strip tab-ids))
                   (fn [cres]
                     (cond
                       (get cres "ok")
                       rt

                       (= "busy" (get-in cres ["error" "error" "code"]))
                       (record-step-error rt change-idx planned-by-idx (get cres "error"))

                       :else
                       (.then (close-each edge call-fn tab-ids)
                              (fn [eres]
                                (if (get eres "ok")
                                  rt
                                  (record-step-error
                                   rt change-idx planned-by-idx (get eres "error")))))))))

          "wait-for-load"
          (let [ids (into []
                          (keep (fn [entry]
                                  (let [r (resolve-tab rt (get entry "tab"))]
                                    (when (get r "ok")
                                      (get r "value")))))
                          (get step "tabs"))]
            (.then (wait-for-tabs edge ids (+ started (get step "timeoutMs")))
                   (fn [loading]
                     (assoc rt :loading loading))))

          "discard-tab"
          (let [tres (resolve-tab rt (get step "tab"))]
            (if-not (get tres "ok")
              (js/Promise.resolve
               (record-step-error rt change-idx planned-by-idx (get tres "error")))
              (let [orig-id (get tres "value")]
                (.then (call-fn #(tab-strip/discard-tab strip orig-id))
                       (fn [dres]
                         (if-not (get dres "ok")
                           (record-step-error rt change-idx planned-by-idx (get dres "error"))
                           (let [rep-id (get-in dres ["value" "id"])]
                             (if (and (some? rep-id) (not= rep-id orig-id))
                               (assoc-in rt [:new-ids change-idx] rep-id)
                               rt)))))))))))))

(defn run-steps
  "Executes compiled apply `input` steps sequentially through `edge`, returning
  a Promise of `{\"response\" ... \"affectedTabs\" ...}`."
  [edge input]
  (let [steps-vec (vec (get input "steps"))
        planned-applied (vec (get input "plannedApplied"))
        unchanged (vec (get input "unchanged"))
        init-skipped (vec (get input "skipped"))
        init-affected (vec (get input "affectedTabs"))
        planned-by-idx (into {} (map (fn [item] [(get item "index") item])) planned-applied)
        step-count (count steps-vec)
        execute (fn execute [idx rt]
                  (if (or (>= idx step-count) (tab-strip/abandoned? edge))
                    (js/Promise.resolve rt)
                    (.then (run-one-step edge (nth steps-vec idx) rt planned-by-idx)
                           (fn [next-rt]
                             (execute (inc idx) next-rt)))))]
    (-> (execute 0 initial-runtime)
        (.then
         (fn [final-rt]
           (let [applied
                 (into []
                       (keep (fn [item]
                               (let [idx (get item "index")]
                                 (when (and (not (contains? (:mid-flight-skipped final-rt) idx))
                                            (not (contains? (:mid-flight-failed final-rt) idx)))
                                   (let [assigned-id (or (get item "id")
                                                         (get (:created-ids final-rt) idx))
                                         new-id (get (:new-ids final-rt) idx)]
                                     (cond-> item
                                       (some? assigned-id) (assoc "id" assigned-id)
                                       (some? new-id) (assoc "newId" new-id)))))))
                       planned-applied)
                 skipped
                 (->> (into init-skipped (vals (:mid-flight-skipped final-rt)))
                      (sort-by #(get % "index"))
                      vec)
                 failed
                 (->> (vals (:mid-flight-failed final-rt))
                      (sort-by #(get % "index"))
                      vec)
                 affected
                 (mapv (fn [entry]
                         (if-not (contains? entry "id")
                           entry
                           (let [eid (get entry "id")
                                 matched (first (filter #(= eid (get % "id")) applied))]
                             (if (contains? matched "newId")
                               (assoc entry "newId" (get matched "newId"))
                               entry))))
                       init-affected)]
             {"response" {"protocol" proto/protocol-version
                          "ok" true
                          "command" "apply"
                          "dryRun" false
                          "applied" applied
                          "unchanged" unchanged
                          "skipped" skipped
                          "failed" failed
                          "loading" (:loading final-rt)}
              "affectedTabs" affected})))
        (.catch
         (fn [err]
           {"response" (internal (str "executing apply steps failed: "
                                      (tab-strip/message-of err)))
            "affectedTabs" init-affected})))))
