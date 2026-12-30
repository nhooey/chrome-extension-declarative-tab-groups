(ns dtg.command.install-plan
  "Pure planner for `declarative-tab-groups install` and `uninstall`."
  (:require [clojure.string :as str]
            [dtg.command.layout :as layout]
            [dtg.host.socket-path :as sp]
            [dtg.protocol :as proto]))

(set! *warn-on-reflection* true)

(defn- absolute-variable [env k]
  (let [v (get env k)]
    (when (and (string? v) (sp/absolute-path? v))
      v)))

(defn- make-place [path mark]
  {:path path
   :folder (sp/socket-folder path)
   :mark mark})

(defn places
  "Computes the user-level symlink destinations for Chrome, Brave, and the
  unpacked extension."
  [env]
  (if-let [home (absolute-variable env "HOME")]
    (let [data (or (absolute-variable env "XDG_DATA_HOME")
                   (sp/join-path home ".local/share"))]
      (proto/succeed
       {:host-manifest (make-place
                        (sp/join-path home
                                      (get-in layout/home-layout ["hostManifests" "chrome"])
                                      layout/host-manifest-file)
                        layout/package-host-manifest)
        :brave-host-manifest (make-place
                              (sp/join-path home
                                            (get-in layout/home-layout ["hostManifests" "brave"])
                                            layout/host-manifest-file)
                              layout/package-host-manifest)
        :extension (make-place
                    (sp/join-path data (get layout/home-layout "extension"))
                    (get layout/package-layout "extension"))}))
    (proto/fail "HOME must be an absolute path")))

(defn place-list [at]
  [(:host-manifest at)
   (:brave-host-manifest at)
   (:extension at)])

(defn links-to [root at-places]
  (mapv (fn [place]
          (assoc place :target (sp/join-path root (:mark place))))
        at-places))

(defn ours?
  "True iff `target` is an absolute path ending with `/<mark>`."
  [target mark]
  (and (sp/absolute-path? target)
       (str/ends-with? target (str "/" mark))))

(defn- not-ours-reason [at]
  (case (:kind at)
    :missing nil
    :folder "is a folder, not this tool's link"
    :other "is a file, not this tool's link"
    :link (str "is a link to " (:target at) ", which is not this tool's")))

(defn- folder-step [view]
  (case (get-in view [:folder :kind])
    :folder []
    :missing [{:kind :make-folder :path (get-in view [:link :folder])}]
    (:link :other) [{:kind :refuse
                     :path (get-in view [:link :folder])
                     :reason "is not a folder, and cannot be made one"}]))

(defn- link-step [{:keys [link at]}]
  (let [{:keys [path target mark]} link]
    (cond
      (and (= :link (:kind at)) (= (:target at) target))
      {:kind :keep-link :path path :target target}

      (and (= :link (:kind at)) (ours? (:target at) mark))
      {:kind :replace-link :path path :target target :previous (:target at)}

      :else
      (if-let [reason (not-ours-reason at)]
        {:kind :refuse :path path :reason reason}
        {:kind :link :path path :target target}))))

(defn- view-steps [view]
  (if (= :missing (get-in view [:target :kind]))
    [{:kind :refuse
      :path (get-in view [:link :target])
      :reason "is missing from the package"}]
    (conj (vec (folder-step view)) (link-step view))))

(defn plan-install
  "Produces ordered install steps, deduplicating `make-folder` steps."
  [views]
  (let [raw-steps (into [] (mapcat view-steps) views)]
    (loop [xs raw-steps
           seen-folders #{}
           acc []]
      (if (empty? xs)
        acc
        (let [st (first xs)]
          (if (= :make-folder (:kind st))
            (if (contains? seen-folders (:path st))
              (recur (rest xs) seen-folders acc)
              (recur (rest xs) (conj seen-folders (:path st)) (conj acc st)))
            (recur (rest xs) seen-folders (conj acc st))))))))

(defn refusals [steps]
  (filterv #(= :refuse (:kind %)) steps))

(defn plan-uninstall [views]
  (mapv (fn [{:keys [place at]}]
          (if (and (= :link (:kind at)) (ours? (:target at) (:mark place)))
            {:kind :remove-link :path (:path place) :target (:target at)}
            (if-let [reason (not-ours-reason at)]
              {:kind :leave :path (:path place) :reason reason}
              {:kind :absent :path (:path place)})))
        views))

(defn describe-install-step ^String [step]
  (case (:kind step)
    :make-folder (str "make folder " (:path step))
    :link (str "link " (:path step) " -> " (:target step))
    :replace-link (str "replace link " (:path step) " -> " (:previous step) " with -> " (:target step))
    :keep-link (str "keep link " (:path step) " -> " (:target step))
    :refuse (str "refuse: " (:path step) " " (:reason step))))

(defn describe-uninstall-step ^String [step]
  (case (:kind step)
    :remove-link (str "remove link " (:path step) " -> " (:target step))
    :leave (str "leave " (:path step) ": it " (:reason step))
    :absent (str "nothing at " (:path step))))

(defn loading-instructions ^String [extension-path]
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
