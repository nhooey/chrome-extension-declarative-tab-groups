(ns dtg.console.main
  "Entry point for `console.html`: the sole console namespace reading `js/chrome`
  (`chrome.storage.local`, `chrome.storage.onChanged`, `chrome.runtime.sendMessage`),
  rendering pure-data Hiccup over an immutable Cherry `atom` via `reagami/render`,
  and falling back in `repl-cherry` (`devHarness`) to `dtg.console.dev-fake` on
  `http://127.0.0.1` outside MV3 CSP."
  (:require ["./dev_mode.mjs" :refer [devHarness]]
            [dtg.console.actions :as actions]
            [dtg.console.dev-fake :as dev-fake]
            [dtg.console.editor :as editor]
            [dtg.console.reagami-hiccup :as rh]
            [dtg.console.view :as view]
            [dtg.history :as history]
            [dtg.protocol :as proto]))

(defonce ^:private ui-state
  (atom (view/initial-ui-state (js/Date.now))))

(defonce ^:private edge-ref
  (atom nil))

(declare handle-action!)

(defn- dispatch-actions! [hook-data actions-list]
  (doseq [action actions-list
          :when (vector? action)]
    (handle-action! hook-data action)))

(defn- render! []
  (when (exists? js/document)
    (when-let [root (js/document.getElementById "root")]
      (rh/render! root (view/console-app @ui-state) dispatch-actions!))))

(defn- chrome-extension-context? []
  (and (exists? js/chrome)
       (some? (.-runtime js/chrome))
       (string? (.-id (.-runtime js/chrome)))
       (not= "" (.-id (.-runtime js/chrome)))))

(defn- create-chrome-console-edge []
  {:dev-harness? false
   :read-history
   (fn []
     (.then (.get (.. js/chrome -storage -local) history/history-storage-key)
            (fn [stored]
              (let [raw (when (some? stored)
                          (js->clj (aget stored history/history-storage-key)))]
                (history/parse-stored-history raw)))))

   :subscribe-history
   (fn [on-entries]
     (let [listener (fn [changes area-name]
                      (when (and (= "local" area-name) (some? changes))
                        (when-let [ch (aget changes history/history-storage-key)]
                          (on-entries
                           (history/parse-stored-history
                            (js->clj (aget ch "newValue")))))))]
       (.addListener (.. js/chrome -storage -onChanged) listener)
       (fn []
         (.removeListener (.. js/chrome -storage -onChanged) listener))))

   :send-message
   (fn [message]
     (js/Promise.
      (fn [resolve _reject]
        (.sendMessage (.-runtime js/chrome)
                      (clj->js message)
                      (fn [reply]
                        (let [err (.-lastError (.-runtime js/chrome))]
                          (cond
                            (some? err)
                            (resolve {"ok" false
                                      "error" (or (.-message err) "runtime error")})

                            (some? reply)
                            (let [decoded (js->clj reply)]
                              (if (and (map? decoded) (contains? decoded "ok"))
                                (resolve decoded)
                                (resolve {"ok" false
                                          "error" "empty reply from service worker"})))

                            :else
                            (resolve {"ok" false
                                      "error" "empty reply from service worker"}))))))))})

(defn- flash! [kind text]
  (swap! ui-state assoc :toast {:kind kind :text text}))

(defn- execute-request! [request]
  (when-let [edge @edge-ref]
    (swap! ui-state assoc :busy? true :clear-armed? false)
    (-> ((:send-message edge) {"type" "execute" "request" request})
        (.then
         (fn [reply]
           (if-not (true? (get reply "ok"))
             (flash! :error (or (get reply "error") "request failed"))
             (when-let [resp (get reply "response")]
               (if-not (true? (get resp "ok"))
                 (flash! :error
                         (str (get-in resp ["error" "code"])
                              ": "
                              (get-in resp ["error" "message"])))
                 (flash! :info (str "Executed " (get resp "command") " successfully.")))))
           reply))
        (.finally
         (fn []
           (swap! ui-state assoc :busy? false))))))

(defn- refresh-tree! []
  (when-let [edge @edge-ref]
    (swap! ui-state assoc :tree-loading? true :tree-error nil)
    (-> ((:send-message edge)
         {"type" "execute"
          "request" {"protocol" proto/protocol-version
                     "command" "query"
                     "depth" "tabs"
                     "meta" {"caller" "console"
                             "reason" "Refresh live tree inspector"}}})
        (.then
         (fn [reply]
           (swap! ui-state assoc :tree-loading? false)
           (cond
             (not (true? (get reply "ok")))
             (swap! ui-state assoc :tree-error (or (get reply "error") "query failed"))

             (not (contains? reply "response"))
             (swap! ui-state assoc :tree-error "Unexpected reply from service worker.")

             (not (true? (get-in reply ["response" "ok"])))
             (swap! ui-state assoc :tree-error
                    (str (get-in reply ["response" "error" "code"])
                         ": "
                         (get-in reply ["response" "error" "message"])))

             (= "query" (get-in reply ["response" "command"]))
             (swap! ui-state assoc
                    :tree (get reply "response")
                    :now-ms (js/Date.now))))))))

(defn- copy-to-clipboard! [text label]
  (-> (js/navigator.clipboard.writeText text)
      (.then
       (fn [_] (flash! :info (str "Copied " label " to clipboard.")))
       (fn [err]
         (flash! :error
                 (str "Clipboard write failed: "
                      (if (instance? js/Error err) (.-message err) (str err))))))))

(defn- export-jsonl! []
  (let [entries (:entries @ui-state)
        content (actions/to-jsonl entries)
        blob (js/Blob. #js [content] (js-obj "type" "application/x-ndjson"))
        url (js/URL.createObjectURL blob)
        anchor (js/document.createElement "a")]
    (set! (.-href anchor) url)
    (set! (.-download anchor) "declarative-tab-groups-history.jsonl")
    (.click anchor)
    (js/URL.revokeObjectURL url)
    (flash! :info (str "Exported " (count entries) " entries as JSONL."))))

(defn- clear-history! []
  (if-not (:clear-armed? @ui-state)
    (swap! ui-state assoc :clear-armed? true)
    (when-let [edge @edge-ref]
      (swap! ui-state assoc :clear-armed? false)
      (.then ((:send-message edge) {"type" "clear-history"})
             (fn [reply]
               (if-not (true? (get reply "ok"))
                 (flash! :error (or (get reply "error") "Failed to clear history."))
                 (do
                   (swap! ui-state assoc :entries [])
                   (flash! :info "Cleared command history."))))))))

(defn- load-into-editor! [request]
  (swap! ui-state assoc
         :draft (actions/format-pretty-request request)
         :view :workbench)
  (flash! :info "Loaded request into editor."))

(defn- run-draft! []
  (let [checked (editor/validate-draft-text (:draft @ui-state))]
    (if-not (:ok checked)
      (flash! :error (:message checked))
      (execute-request! (:request checked)))))

(defn- resolve-arg [hook-data arg]
  (if (= :event/target-value arg)
    (some-> ^js (:dom-event hook-data)
            .-target
            .-value)
    arg))

(defn- handle-action! [hook-data [action-id & raw-args]]
  (let [args (mapv #(resolve-arg hook-data %) raw-args)]
    (case action-id
      :editor/mount
      (editor/mount-editor!
       {:node (:node hook-data)
        :remember (:remember hook-data)
        :initial-value (first args)
        :on-change (fn [next-doc]
                     (let [desired (or next-doc "")]
                       (when (not= desired (:draft @ui-state))
                         (swap! ui-state assoc :draft desired))))
        :on-execute run-draft!})

      :editor/sync
      (editor/sync-editor! (:memory hook-data) (first args))

      :editor/unmount
      (editor/unmount-editor! (:memory hook-data))

      :action/set-view
      (let [next-view (first args)]
        (swap! ui-state assoc :view next-view)
        (when (and (= :tree next-view)
                   (nil? (:tree @ui-state))
                   (not (:tree-loading? @ui-state)))
          (refresh-tree!)))

      :action/set-draft
      (let [desired (or (first args) "")]
        (when (not= desired (:draft @ui-state))
          (swap! ui-state assoc :draft desired)))

      :action/set-filter
      (swap! ui-state assoc :filter-key (first args))

      :action/set-search
      (swap! ui-state assoc :search (or (first args) ""))

      :action/dismiss-toast
      (swap! ui-state assoc :toast nil)

      :action/run-draft
      (run-draft!)

      :action/execute-request
      (execute-request! (first args))

      :action/load-editor
      (load-into-editor! (first args))

      :action/copy-json
      (copy-to-clipboard! (actions/format-pretty-request (first args)) "JSON")

      :action/copy-cli
      (copy-to-clipboard! (actions/to-cli-command (first args)) "CLI")

      :action/reopen-tab
      (execute-request! (actions/reopen-tab-request (first args) (second args)))

      :action/export-jsonl
      (export-jsonl!)

      :action/clear-history
      (clear-history!)

      :action/cancel-clear
      (swap! ui-state assoc :clear-armed? false)

      :action/refresh-tree
      (refresh-tree!)

      :action/insert-snippet
      (when-let [snippet (actions/snippet-for-node (first args))]
        (load-into-editor! snippet))

      nil)))

(defn init! []
  (when (exists? js/document)
    (add-watch ui-state :reagami-render
               (fn [_ _ old-state next-state]
                 (when (not= old-state next-state)
                   (render!))))
    (let [edge (if (chrome-extension-context?)
                 (create-chrome-console-edge)
                 (when (true? devHarness)
                   (dev-fake/create-fake-console-edge)))]
      (reset! edge-ref edge)
      (if (nil? edge)
        (do
          (swap! ui-state assoc :loading-history? false)
          (flash! :error "Chrome extension runtime is unavailable."))
        (do
          (swap! ui-state assoc :dev-harness? (boolean (:dev-harness? edge)))
          (-> ((:read-history edge))
              (.then
               (fn [loaded]
                 (swap! ui-state assoc
                        :entries loaded
                        :loading-history? false))
               (fn [err]
                 (swap! ui-state assoc :loading-history? false)
                 (flash! :error
                         (str "Failed to read history: "
                              (if (instance? js/Error err) (.-message err) (str err)))))))
          ((:subscribe-history edge)
           (fn [next-entries]
             (swap! ui-state assoc
                    :entries next-entries
                    :now-ms (js/Date.now)))))))
    (js/window.setInterval
     (fn [] (swap! ui-state assoc :now-ms (js/Date.now)))
     15000)
    (render!)))

(init!)
