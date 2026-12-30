(ns dtg.console.editor
  "CodeMirror 6 JSON request editor integrated with Replicant via pure-data
  `:replicant/on-mount`, `:replicant/on-update`, and `:replicant/on-unmount`
  lifecycle hooks (`basicSetup`, `@codemirror/lang-json`, `@codemirror/lint`
  backed by live `.cljc` Malli `dtg.protocol/validate-request`, and `oneDark`)."
  (:require ["@codemirror/lang-json" :refer [json jsonParseLinter]]
            ["@codemirror/lint" :refer [lintGutter linter]]
            ["@codemirror/state" :refer [Compartment EditorState Prec]]
            ["@codemirror/theme-one-dark" :refer [oneDark]]
            ["@codemirror/view" :refer [EditorView keymap]]
            ["codemirror" :refer [basicSetup]]
            [clojure.string :as str]
            [dtg.protocol :as proto]))

(defn validate-draft-text
  "Parses and validates raw JSON editor text against protocol 2's closed Malli
  schemas, returning `{:ok true :request req}` or `{:ok false :message msg}`."
  [text]
  (if (str/blank? (or text ""))
    {:ok false :message "Enter a protocol 2 JSON request."}
    (let [parsed (try
                   {:ok true :value (js->clj (js/JSON.parse text))}
                   (catch :default err
                     {:ok false
                      :message (str "Invalid JSON: "
                                    (if (instance? js/Error err)
                                      (.-message err)
                                      (str err)))}))]
      (if-not (:ok parsed)
        parsed
        (let [checked (proto/validate-request (:value parsed))]
          (if (get checked "ok")
            {:ok true :request (get checked "value")}
            {:ok false
             :message (str (get-in checked ["error" "error" "code"])
                           ": "
                           (get-in checked ["error" "error" "message"]))}))))))

(def ^:private json-syntax-linter
  (jsonParseLinter))

(defn- doc-string [^js state]
  (.toString ^js (.-doc state)))

(def ^:private protocol-linter
  (linter
   (fn [^js view]
     (let [^js syntax-diags (json-syntax-linter view)]
       (if (pos? (.-length syntax-diags))
         syntax-diags
         (let [text (doc-string (.-state view))
               checked (validate-draft-text text)]
           (if (:ok checked)
             #js []
             #js [(js-obj "from" 0
                          "to" (count text)
                          "severity" "error"
                          "message" (:message checked))])))))))

(defn json-editor
  "Returns pure-data Replicant Hiccup for the CodeMirror 6 JSON editor."
  [draft]
  [:div {:replicant/key "dtg-codemirror-editor"
         :replicant/on-mount [[:editor/mount draft]]
         :replicant/on-update [[:editor/sync draft]]
         :replicant/on-unmount [[:editor/unmount]]}])

(defn mount-editor!
  "Mounts a CodeMirror 6 `EditorView` inside `node` and remembers its instance
  and theme listener in Replicant node memory."
  [{:keys [node remember on-change on-execute initial-value]}]
  (let [^js theme-comp (Compartment.)
        ^js dark-media (js/window.matchMedia "(prefers-color-scheme: dark)")
        exec-keymap (.highest ^js Prec
                              (.of ^js keymap
                                   #js [(js-obj "key" "Mod-Enter"
                                                "run" (fn []
                                                        (on-execute)
                                                        true))]))
        update-ext (.of ^js (.-updateListener ^js EditorView)
                        (fn [^js update-obj]
                          (when (true? (.-docChanged update-obj))
                            (on-change (doc-string (.-state update-obj))))))
        extensions #js [basicSetup
                        (json)
                        (lintGutter)
                        protocol-linter
                        (.of theme-comp (if (true? (.-matches dark-media))
                                          oneDark
                                          #js []))
                        exec-keymap
                        update-ext]
        state (.create ^js EditorState
                       (js-obj "doc" (or initial-value "")
                               "extensions" extensions))
        ^js editor (EditorView. (js-obj "state" state
                                        "parent" node))
        on-theme (fn [^js ev]
                   (.dispatch editor
                              (js-obj "effects"
                                      (.reconfigure theme-comp
                                                    (if (true? (.-matches ev))
                                                      oneDark
                                                      #js [])))))]
    (.addEventListener dark-media "change" on-theme)
    (remember {:editor editor
               :dark-media dark-media
               :on-theme on-theme})))

(defn sync-editor!
  "Synchronizes external draft updates (templates, Edit copy, Live Tree snippets)
  into the mounted CodeMirror 6 instance without clobbering identical cursor state."
  [memory next-value]
  (when-let [^js editor (:editor memory)]
    (let [current (doc-string (.-state editor))
          desired (or next-value "")]
      (when (not= current desired)
        (.dispatch editor
                   (js-obj "changes" (js-obj "from" 0
                                             "to" (count current)
                                             "insert" desired)))))))

(defn unmount-editor!
  "Cleans up theme listener and destroys the CodeMirror 6 instance on unmount."
  [memory]
  (when-let [^js dark-media (:dark-media memory)]
    (when-let [on-theme (:on-theme memory)]
      (.removeEventListener dark-media "change" on-theme)))
  (when-let [^js editor (:editor memory)]
    (.destroy editor)))
