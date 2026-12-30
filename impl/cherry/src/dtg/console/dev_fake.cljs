(ns dtg.console.dev-fake
  "In-memory Chrome fake powering the `http://127.0.0.1` Reagami console
  workbench harness (`repl-cherry`), running the real `dtg.extension.commands`
  engine and `dtg.history` ring buffer without `chrome-extension://` CSP blocks."
  (:require [dtg.extension.commands :as commands]
            [dtg.extension.queue :as queue]
            [dtg.history :as history]
            [dtg.protocol :as proto]))

(defn- initial-fake-browser [now-ms]
  {:next-id 100
   :last-focused-window-id 1
   :windows {1 {"id" 1 "focused" true}
             2 {"id" 2 "focused" false}}
   :groups {10 {"id" 10
                "windowId" 1
                "title" "Cherry & Reagami"
                "color" "blue"
                "collapsed" false}
            20 {"id" 20
                "windowId" 2
                "title" "Review Queue"
                "color" "green"
                "collapsed" true}}
   :tabs [{:id 101
           :windowId 1
           :groupId 10
           :index 0
           :url "https://github.com/squint-cljs/cherry"
           :title "squint-cljs/cherry: ClojureScript to ES6 module compiler"
           :status "complete"
           :active true
           :pinned false
           :discarded false
           :frozen false
           :autoDiscardable true
           :audible false
           :muted false
           :lastAccessed (- now-ms 15000)}
          {:id 102
           :windowId 1
           :groupId 10
           :index 1
           :url "https://github.com/squint-cljs/reagami"
           :title "reagami — Lightweight Hiccup DOM rendering"
           :status "complete"
           :active false
           :pinned false
           :discarded false
           :frozen false
           :autoDiscardable true
           :audible false
           :muted false
           :lastAccessed (- now-ms 420000)}
          {:id 103
           :windowId 1
           :groupId -1
           :index 2
           :url "https://github.com/squint-cljs/squint"
           :title "squint-cljs/squint: Light-weight ClojureScript dialect"
           :status "complete"
           :active false
           :pinned false
           :discarded true
           :frozen false
           :autoDiscardable true
           :audible false
           :muted false
           :lastAccessed (- now-ms 3600000)}
          {:id 201
           :windowId 2
           :groupId 20
           :index 0
           :url "https://esbuild.github.io/"
           :title "esbuild — An extremely fast bundler for the web"
           :status "complete"
           :active true
           :pinned false
           :discarded false
           :frozen false
           :autoDiscardable true
           :audible false
           :muted false
           :lastAccessed (- now-ms 900000)}]})

(defn- tab->raw [t]
  {"id" (:id t)
   "windowId" (:windowId t)
   "groupId" (:groupId t)
   "index" (:index t)
   "url" (:url t)
   "title" (:title t)
   "status" (:status t)
   "active" (:active t)
   "pinned" (:pinned t)
   "discarded" (:discarded t)
   "frozen" (:frozen t)
   "autoDiscardable" (:autoDiscardable t)
   "audible" (:audible t)
   "mutedInfo" {"muted" (:muted t)}
   "lastAccessed" (:lastAccessed t)})

(defn- reindex-tabs [tabs]
  (->> (group-by :windowId tabs)
       (mapcat (fn [[_ wtabs]]
                 (map-indexed (fn [idx t] (assoc t :index idx))
                              (sort-by :index wtabs))))
       vec))

(defn- alloc-id! [db]
  (let [n (:next-id @db)]
    (swap! db update :next-id inc)
    n))

(defn- make-fake-strip [db]
  {:get-tab
   (fn [tab-id]
     (if-let [t (first (filter #(= tab-id (:id %)) (:tabs @db)))]
       (js/Promise.resolve (tab->raw t))
       (js/Promise.reject (js/Error. (str "No tab with id: " tab-id)))))

   :create-tab
   (fn [props]
     (let [tid (alloc-id! db)
           wid (get props "windowId")
           url (get props "url")
           new-t {:id tid
                  :windowId wid
                  :groupId -1
                  :index (or (get props "index") 9999)
                  :url url
                  :title url
                  :status "complete"
                  :active false
                  :pinned (boolean (get props "pinned"))
                  :discarded false
                  :frozen false
                  :autoDiscardable true
                  :audible false
                  :muted false
                  :lastAccessed (js/Date.now)}]
       (swap! db update :tabs #(reindex-tabs (conj % new-t)))
       (js/Promise.resolve (tab->raw new-t))))

   :update-tab
   (fn [tab-id props]
     (swap! db update :tabs
            (fn [tabs]
              (mapv (fn [t]
                      (if (not= tab-id (:id t))
                        t
                        (cond-> t
                          (contains? props "url")
                          (assoc :url (get props "url") :title (get props "url"))
                          (contains? props "pinned")
                          (assoc :pinned (boolean (get props "pinned")))
                          (contains? props "autoDiscardable")
                          (assoc :autoDiscardable (boolean (get props "autoDiscardable")))
                          (contains? props "muted")
                          (assoc :muted (boolean (get props "muted"))))))
                    tabs)))
     (let [t (first (filter #(= tab-id (:id %)) (:tabs @db)))]
       (js/Promise.resolve (when t (tab->raw t)))))

   :move-tab
   (fn [tab-id props]
     (swap! db update :tabs
            (fn [tabs]
              (reindex-tabs
               (mapv (fn [t]
                       (if (not= tab-id (:id t))
                         t
                         (cond-> (assoc t :index (get props "index"))
                           (contains? props "windowId")
                           (assoc :windowId (get props "windowId") :groupId -1))))
                     tabs))))
     (js/Promise.resolve nil))

   :group-tabs
   (fn [options]
     (let [raw-ids (get options "tabIds")
           id-set (set (if (number? raw-ids) [raw-ids] raw-ids))
           gid (if (contains? options "groupId")
                 (get options "groupId")
                 (let [new-gid (alloc-id! db)
                       wid (get-in options ["createProperties" "windowId"])]
                   (swap! db assoc-in [:groups new-gid]
                          {"id" new-gid
                           "windowId" wid
                           "title" ""
                           "color" "grey"
                           "collapsed" false})
                   new-gid))
           grp-win (get-in @db [:groups gid "windowId"])]
       (swap! db update :tabs
              (fn [tabs]
                (reindex-tabs
                 (mapv (fn [t]
                         (if (contains? id-set (:id t))
                           (assoc t :groupId gid :windowId (or grp-win (:windowId t)))
                           t))
                       tabs))))
       (js/Promise.resolve gid)))

   :ungroup-tabs
   (fn [tab-ids]
     (let [id-set (set tab-ids)]
       (swap! db update :tabs
              (fn [tabs]
                (mapv #(if (contains? id-set (:id %)) (assoc % :groupId -1) %) tabs)))
       (js/Promise.resolve nil)))

   :discard-tab
   (fn [tab-id]
     (swap! db update :tabs
            (fn [tabs]
              (mapv #(if (= tab-id (:id %)) (assoc % :discarded true) %) tabs)))
     (let [t (first (filter #(= tab-id (:id %)) (:tabs @db)))]
       (js/Promise.resolve (when t (tab->raw t)))))

   :remove-tabs
   (fn [tab-ids]
     (let [id-set (set tab-ids)]
       (swap! db
              (fn [cur]
                (let [remaining (reindex-tabs (vec (remove #(contains? id-set (:id %)) (:tabs cur))))
                      live-wins (set (map :windowId remaining))
                      live-grps (set (filter pos? (map :groupId remaining)))]
                  (-> cur
                      (assoc :tabs remaining)
                      (update :windows #(into {} (filter (fn [[k _]] (contains? live-wins k))) %))
                      (update :groups #(into {} (filter (fn [[k _]] (contains? live-grps k))) %))))))
       (js/Promise.resolve nil)))

   :query-groups
   (fn []
     (js/Promise.resolve (vec (vals (:groups @db)))))

   :update-group
   (fn [group-id props]
     (swap! db update-in [:groups group-id]
            (fn [g]
              (when g
                (cond-> g
                  (contains? props "title") (assoc "title" (get props "title"))
                  (contains? props "color") (assoc "color" (get props "color"))
                  (contains? props "collapsed") (assoc "collapsed" (get props "collapsed"))))))
     (js/Promise.resolve (get-in @db [:groups group-id])))

   :get-all-windows
   (fn []
     (let [cur @db
           by-win (group-by :windowId (:tabs cur))]
       (js/Promise.resolve
        (mapv (fn [[wid w]]
                (assoc w "tabs" (mapv tab->raw (sort-by :index (get by-win wid [])))))
              (sort-by first (:windows cur))))))

   :get-last-focused-window
   (fn []
     (let [cur @db
           wid (or (:last-focused-window-id cur) (first (keys (:windows cur))))]
       (if-let [w (get-in cur [:windows wid])]
         (js/Promise.resolve w)
         (js/Promise.reject (js/Error. "No focused normal window")))))

   :create-window
   (fn [data]
     (let [wid (alloc-id! db)
           tid (alloc-id! db)
           url (get data "url")
           new-t {:id tid
                  :windowId wid
                  :groupId -1
                  :index 0
                  :url url
                  :title url
                  :status "complete"
                  :active true
                  :pinned false
                  :discarded false
                  :frozen false
                  :autoDiscardable true
                  :audible false
                  :muted false
                  :lastAccessed (js/Date.now)}
           win {"id" wid "focused" false}]
       (swap! db (fn [cur]
                   (-> cur
                       (assoc-in [:windows wid] win)
                       (update :tabs conj new-t))))
       (js/Promise.resolve (assoc win "tabs" [(tab->raw new-t)]))))

   :execute-form-check
   (fn [_tab-id]
     (js/Promise.resolve #js [(js-obj "result" false)]))

   :allowed-file-scheme-access?
   (fn []
     (js/Promise.resolve true))})

(defn create-fake-console-edge
  "Creates an interactive in-memory console edge matching the Chrome console
  interface (`:dev-harness? true`, `:read-history`, `:subscribe-history`,
  `:send-message`)."
  []
  (let [now-ms (js/Date.now)
        db (atom (initial-fake-browser now-ms))
        entries (atom [])
        listeners (atom #{})
        entry-seq (atom 0)
        enqueue (queue/create-queue queue/max-waiting)
        services {:tab-strip (make-fake-strip db)
                  :clock {:now (fn [] (js/Date.now))
                          :sleep (fn [ms & [signal]]
                                   (js/Promise.
                                    (fn [resolve _]
                                      (let [t (js/setTimeout resolve ms)]
                                        (when (some? signal)
                                          (.addEventListener
                                           ^js signal "abort"
                                           (fn [] (js/clearTimeout t))
                                           (js-obj "once" true)))))))}
                  :versions (fn []
                              (js/Promise.resolve
                               {"extension" "0.2.0-cherry-dev"
                                "browser" {"name" "Google Chrome"
                                           "version" "126.0.0.0 (localhost fake)"}}))}
        notify! (fn [next-entries]
                  (doseq [cb @listeners]
                    (cb next-entries)))]
    {:dev-harness? true
     :read-history (fn [] (js/Promise.resolve @entries))
     :subscribe-history (fn [cb]
                          (swap! listeners conj cb)
                          (fn [] (swap! listeners disj cb)))
     :send-message
     (fn [msg]
       (case (get msg "type")
         "clear-history"
         (do
           (reset! entries [])
           (notify! [])
           (js/Promise.resolve {"ok" true "cleared" true}))

         "execute"
         (let [checked (proto/validate-request (get msg "request"))]
           (if-not (get checked "ok")
             (js/Promise.resolve {"ok" true "response" (get checked "error")})
             (let [req (get checked "value")]
               (enqueue
                (fn []
                  (let [started (js/Date.now)]
                    (.then (commands/handle-request services req)
                           (fn [handled]
                             (let [finished (js/Date.now)
                                   n (swap! entry-seq inc)
                                   entry (history/create-history-entry
                                          {"id" (str finished "-" n)
                                           "at" finished
                                           "durationMs" (- finished started)
                                           "source" "console"
                                           "request" req
                                           "response" (get handled "response")
                                           "summary" (get handled "summary")})
                                   next-list (swap! entries #(history/append-history % entry))]
                               (notify! next-list)
                               {"ok" true "response" (get handled "response")})))))
                (fn []
                  {"ok" true
                   "response" (proto/failure
                               "busy"
                               (str queue/max-waiting " requests already wait in the queue"))})))))

         (js/Promise.resolve {"ok" false "error" "unknown console message"})))}))
