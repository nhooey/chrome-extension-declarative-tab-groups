(ns dtg.command.install
  "Filesystem edge executing `install` and `uninstall` plans on macOS."
  {:clj-kondo/config '{:linters {:unresolved-symbol {:exclude [js-await]}}}}
  (:require ["node:fs/promises" :as fsp]
            [dtg.command.help :as help]
            [dtg.command.install-plan :as plan]
            [dtg.command.layout :as layout]
            [dtg.command.output :as out]))

(def ^:private folder-mode 0x1ed)
(def ^:private dry-run-note "--dry-run: nothing is changed")

(defn- code-of [err]
  (when (some? err)
    (when-let [c (.-code err)]
      (str c))))

(defn- message-of [err]
  (or (ex-message err) (str err)))

(defn- absent-or-throw [err entry]
  (let [c (code-of err)]
    (if (or (= c "ENOENT") (= c "ENOTDIR"))
      entry
      (throw err))))

(defn- ^:async look-at-path [p]
  (try
    (let [st (js-await (fsp/lstat p))]
      (cond
        (.isSymbolicLink st) {:kind "link" :target (js-await (fsp/readlink p))}
        (.isDirectory st) {:kind "folder"}
        :else {:kind "other"}))
    (catch :default err
      (absent-or-throw err {:kind "missing"}))))

(defn- ^:async look-through-path [p]
  (try
    (if (.isDirectory (js-await (fsp/stat p)))
      {:kind "folder"}
      {:kind "other"})
    (catch :default err
      (let [there? (try
                     (js-await (fsp/lstat p))
                     true
                     (catch :default _ false))]
        (if there?
          {:kind "other"}
          (absent-or-throw err {:kind "missing"}))))))

(defn- ^:async make-folder-at [p]
  (js-await (fsp/mkdir p #js {:recursive true :mode folder-mode})))

(def node-files
  {:real-path (fn [p] (fsp/realpath p))
   :look-at look-at-path
   :look-through look-through-path
   :make-folder make-folder-at
   :link (fn [p target] (fsp/symlink target p))
   :remove-link (fn [p] (fsp/unlink p))})

(defn- failed [stdout msg]
  {:stdout stdout
   :stderr (str help/program ": " msg "\n")
   :status (:failure out/exit-codes)})

(defn- join-lines [lines]
  (apply str (map #(str % "\n") lines)))

(defn- ^:async carry-out [steps describe-fn act-fn]
  (loop [idx 0
         done []]
    (if (>= idx (count steps))
      {:done (join-lines done) :error nil}
      (let [step (nth steps idx)
            err (try
                  (js-await (act-fn step))
                  nil
                  (catch :default e e))]
        (if (some? err)
          {:done (join-lines done)
           :error (str (describe-fn step) " failed: " (message-of err))}
          (recur (inc idx) (conj done (describe-fn step))))))))

(defn- ^:async run-install-step [files step]
  (case (:kind step)
    "make-folder" (js-await ((:make-folder files) (:path step)))
    "link" (js-await ((:link files) (:path step) (:target step)))
    "replace-link" (do
                     (js-await ((:remove-link files) (:path step)))
                     (js-await ((:link files) (:path step) (:target step))))
    nil))

(defn- install-act [files]
  #(run-install-step files %))

(defn- ^:async run-uninstall-step [files step]
  (when (= "remove-link" (:kind step))
    (js-await ((:remove-link files) (:path step)))))

(defn- uninstall-act [files]
  #(run-uninstall-step files %))

(defn- ^:async run-install [dry-run? at io]
  (let [files (:files io)
        entry (js-await ((:real-path files) (:entry io)))
        root (layout/package-root-of entry)]
    (if (nil? root)
      (failed ""
              (str "install runs only from an installed package, where the command is "
                   (get layout/package-layout "command")
                   "; it is running from " entry))
      (let [links (plan/links-to root (plan/place-list at))
            views (loop [idx 0
                         acc []]
                    (if (>= idx (count links))
                      acc
                      (let [lnk (nth links idx)
                            v {:link lnk
                               :at (js-await ((:look-at files) (:path lnk)))
                               :folder (js-await ((:look-through files) (:folder lnk)))
                               :target (js-await ((:look-through files) (:target lnk)))}]
                        (recur (inc idx) (conj acc v)))))
            steps (plan/plan-install views)
            refused (plan/refusals steps)]
        (if (seq refused)
          (failed ""
                  (str "install changes nothing, since a path it needs holds something else:\n"
                       (apply str (map #(str "  " (:path %) " " (:reason %) "\n") refused))
                       "Move each away, then run install again."))
          (let [instructions (plan/loading-instructions (get-in at [:extension :path]))]
            (if dry-run?
              {:stdout (str (join-lines (into [dry-run-note] (map plan/describe-install-step) steps))
                            "\n"
                            instructions)
               :stderr ""
               :status (:success out/exit-codes)}
              (let [res (js-await (carry-out steps plan/describe-install-step (install-act files)))]
                (if (nil? (:error res))
                  {:stdout (str (:done res) "\n" instructions)
                   :stderr ""
                   :status (:success out/exit-codes)}
                  (failed (:done res) (:error res)))))))))))

(defn- ^:async run-uninstall [dry-run? at io]
  (let [files (:files io)
        pls (plan/place-list at)
        views (loop [idx 0
                     acc []]
                (if (>= idx (count pls))
                  acc
                  (let [pl (nth pls idx)
                        v {:place pl
                           :at (js-await ((:look-at files) (:path pl)))}]
                    (recur (inc idx) (conj acc v)))))
        steps (plan/plan-uninstall views)]
    (if dry-run?
      {:stdout (join-lines (into [dry-run-note] (map plan/describe-uninstall-step) steps))
       :stderr ""
       :status (:success out/exit-codes)}
      (let [res (js-await (carry-out steps plan/describe-uninstall-step (uninstall-act files)))]
        (if (nil? (:error res))
          {:stdout (:done res)
           :stderr ""
           :status (:success out/exit-codes)}
          (failed (:done res) (:error res)))))))

(defn ^:async run-setup
  "Executes `install` or `uninstall`."
  [cmd io]
  (let [cmd-name (:command cmd)]
    (if (not= "darwin" (:platform io))
      (failed "" (str cmd-name " works only on macOS, and this is " (:platform io)))
      (let [at-res (plan/places (:env io))]
        (if-not (get at-res "ok")
          {:stdout ""
           :stderr (help/usage-text (get at-res "error") cmd-name)
           :status (:usage out/exit-codes)}
          (try
            (if (= "install" cmd-name)
              (js-await (run-install (true? (:dry-run cmd)) (get at-res "value") io))
              (js-await (run-uninstall (true? (:dry-run cmd)) (get at-res "value") io)))
            (catch :default err
              (failed "" (str cmd-name " failed: " (message-of err))))))))))
