(ns dtg.command.install-plan
  "Pure install and uninstall link planning for Chrome and Brave on macOS."
  (:require ["node:path" :as path]
            [clojure.string :as str]
            [dtg.command.layout :as layout]
            [dtg.host.socket-path :as sp]))

(defn- absolute-var [env var-name]
  (let [v (sp/env-var env var-name)]
    (when (and (some? v) (path/isAbsolute v))
      v)))

(defn- make-place [p mark]
  {:path p
   :folder (path/dirname p)
   :mark mark})

(defn places
  "Computes target link places for Chrome host manifest, Brave host manifest, and unpacked extension."
  [env]
  (let [home (absolute-var env "HOME")]
    (if (nil? home)
      {"ok" false "error" "HOME must be an absolute path"}
      (let [data (or (absolute-var env "XDG_DATA_HOME")
                     (path/join home ".local/share"))]
        {"ok" true
         "value" {:host-manifest
                  (make-place (path/join home
                                         (get-in layout/home-layout ["hostManifests" "chrome"])
                                         layout/host-manifest-file)
                              layout/package-host-manifest)
                  :brave-host-manifest
                  (make-place (path/join home
                                         (get-in layout/home-layout ["hostManifests" "brave"])
                                         layout/host-manifest-file)
                              layout/package-host-manifest)
                  :extension
                  (make-place (path/join data (get layout/home-layout "extension"))
                              (get layout/package-layout "extension"))}}))))

(defn place-list [at]
  [(:host-manifest at)
   (:brave-host-manifest at)
   (:extension at)])

(defn links-to [root place-vec]
  (mapv (fn [pl]
          (assoc pl :target (path/join root (:mark pl))))
        place-vec))

(defn ours? [target mark]
  (and (path/isAbsolute target)
       (str/ends-with? target (str "/" mark))))

(defn- not-ours-reason [at]
  (case (:kind at)
    "missing" nil
    "folder" "is a folder, not this tool's link"
    "other" "is a file, not this tool's link"
    "link" (str "is a link to " (:target at) ", which is not this tool's")))

(defn- folder-step [view]
  (case (get-in view [:folder :kind])
    "folder" []
    "missing" [{:kind "make-folder" :path (get-in view [:link :folder])}]
    [{:kind "refuse"
      :path (get-in view [:link :folder])
      :reason "is not a folder, and cannot be made one"}]))

(defn- link-step [{:keys [link at]}]
  (let [p (:path link)
        t (:target link)]
    (cond
      (and (= "link" (:kind at)) (= (:target at) t))
      {:kind "keep-link" :path p :target t}

      (and (= "link" (:kind at)) (ours? (:target at) (:mark link)))
      {:kind "replace-link" :path p :target t :previous (:target at)}

      :else
      (if-let [reason (not-ours-reason at)]
        {:kind "refuse" :path p :reason reason}
        {:kind "link" :path p :target t}))))

(defn- view-steps [view]
  (if (= "missing" (get-in view [:target :kind]))
    [{:kind "refuse"
      :path (get-in view [:link :target])
      :reason "is missing from the package"}]
    (conj (folder-step view) (link-step view))))

(defn plan-install
  "Plans ordered, deduplicated install steps across `views`."
  [views]
  (let [raw-steps (into [] (mapcat view-steps) views)]
    (loop [idx 0
           seen-folders #{}
           acc []]
      (if (>= idx (count raw-steps))
        acc
        (let [step (nth raw-steps idx)]
          (if (and (= "make-folder" (:kind step))
                   (contains? seen-folders (:path step)))
            (recur (inc idx) seen-folders acc)
            (recur (inc idx)
                   (if (= "make-folder" (:kind step))
                     (conj seen-folders (:path step))
                     seen-folders)
                   (conj acc step))))))))

(defn refusals [steps]
  (filterv #(= "refuse" (:kind %)) steps))

(defn plan-uninstall
  "Plans uninstall steps across `views`."
  [views]
  (mapv (fn [{:keys [place at]}]
          (if (and (= "link" (:kind at))
                   (ours? (:target at) (:mark place)))
            {:kind "remove-link" :path (:path place) :target (:target at)}
            (if-let [reason (not-ours-reason at)]
              {:kind "leave" :path (:path place) :reason reason}
              {:kind "absent" :path (:path place)})))
        views))

(defn describe-install-step [step]
  (case (:kind step)
    "make-folder" (str "make folder " (:path step))
    "link" (str "link " (:path step) " -> " (:target step))
    "replace-link" (str "replace link " (:path step) " -> " (:previous step) " with -> " (:target step))
    "keep-link" (str "keep link " (:path step) " -> " (:target step))
    "refuse" (str "refuse: " (:path step) " " (:reason step))))

(defn describe-uninstall-step [step]
  (case (:kind step)
    "remove-link" (str "remove link " (:path step) " -> " (:target step))
    "leave" (str "leave " (:path step) ": it " (:reason step))
    "absent" (str "nothing at " (:path step))))

(defn loading-instructions [extension-path]
  (str "To load the extension in Google Chrome or Brave, once per browser:\n"
       "  1. Open chrome://extensions (or brave://extensions).\n"
       "  2. Turn on \"Developer mode\", at the top right.\n"
       "  3. Click \"Load unpacked\" and choose\n"
       "     " extension-path "\n"
       "     In the file dialog, Command-Shift-G takes a typed path.\n"
       "  4. Optionally, for file:// pages: open the extension's \"Details\" and turn\n"
       "     on \"Allow access to file URLs\".\n"
       "Then \"declarative-tab-groups status\" (or \"--browser brave\") prints the\n"
       "versions of the command, the extension and the browser.\n"))
