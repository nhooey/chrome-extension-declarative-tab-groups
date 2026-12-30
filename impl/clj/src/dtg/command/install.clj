(ns dtg.command.install
  "Filesystem I/O edge for `declarative-tab-groups install` and `uninstall`,
  resolving `realpath` of the invoked executable against `spec/layout.json`."
  (:require [dtg.command.help :as help]
            [dtg.command.install-plan :as plan]
            [dtg.command.layout :as layout]
            [dtg.command.output :as out]
            [dtg.host.unix-fs :as ufs])
  (:import [java.nio.file Files LinkOption]))

(set! *warn-on-reflection* true)

(defn- ex-msg [^Throwable t]
  (or (.getMessage t) (str (class t))))

(def nio-files
  {:real-path (fn [^String path-str]
                (str (.toRealPath (ufs/path-of path-str)
                                  (make-array LinkOption 0))))
   :look-at (fn [^String path-str]
              (if-let [st (ufs/lstat-unix path-str)]
                (cond
                  (:symbolic-link? st)
                  {:kind :link
                   :target (str (Files/readSymbolicLink (ufs/path-of path-str)))}

                  (:directory? st)
                  {:kind :folder}

                  :else
                  {:kind :other})
                {:kind :missing}))
   :look-through (fn [^String path-str]
                   (let [p (ufs/path-of path-str)]
                     (cond
                       (Files/exists p (make-array LinkOption 0))
                       (if (Files/isDirectory p (make-array LinkOption 0))
                         {:kind :folder}
                         {:kind :other})

                       (some? (ufs/lstat-unix path-str))
                       {:kind :other}

                       :else
                       {:kind :missing})))
   :make-folder (fn [^String path-str]
                  (ufs/mkdirs-with-perms! path-str "rwxr-xr-x"))
   :link (fn [^String path-str ^String target-str]
           (Files/createSymbolicLink (ufs/path-of path-str)
                                     (ufs/path-of target-str)
                                     (make-array java.nio.file.attribute.FileAttribute 0))
           nil)
   :remove-link (fn [^String path-str]
                  (Files/delete (ufs/path-of path-str))
                  nil)})

(defn- failed [stdout message]
  {:stdout stdout
   :stderr (str help/program ": " message "\n")
   :status (:failure out/exit-codes)})

(defn- lines-str [xs]
  (apply str (map #(str % "\n") xs)))

(def ^:private dry-run-note "--dry-run: nothing is changed")

(defn- carry-out [steps describe-fn act-fn]
  (loop [xs steps
         done []]
    (if (empty? xs)
      {:done (lines-str done) :error nil}
      (let [step (first xs)
            err (try
                  (act-fn step)
                  nil
                  (catch Throwable t
                    (ex-msg t)))]
        (if (some? err)
          {:done (lines-str done)
           :error (str (describe-fn step) " failed: " err)}
          (recur (rest xs) (conj done (describe-fn step))))))))

(defn- install-act [files]
  (fn [step]
    (case (:kind step)
      :make-folder ((:make-folder files) (:path step))
      :link ((:link files) (:path step) (:target step))
      :replace-link (do
                      ((:remove-link files) (:path step))
                      ((:link files) (:path step) (:target step)))
      (:keep-link :refuse) nil)))

(defn- uninstall-act [files]
  (fn [step]
    (when (= :remove-link (:kind step))
      ((:remove-link files) (:path step)))))

(defn- run-install [dry-run? at io]
  (let [files (:files io)
        entry ((:real-path files) (:entry io))
        root (layout/package-root-of entry)]
    (if (nil? root)
      (failed ""
              (str "install runs only from an installed package, where the command is "
                   (get layout/package-layout "command")
                   "; it is running from " entry))
      (let [links (plan/links-to root (plan/place-list at))
            views (mapv (fn [lnk]
                          {:link lnk
                           :at ((:look-at files) (:path lnk))
                           :folder ((:look-through files) (:folder lnk))
                           :target ((:look-through files) (:target lnk))})
                        links)
            steps (plan/plan-install views)
            refused (plan/refusals steps)]
        (if (seq refused)
          (failed ""
                  (str "install changes nothing, since a path it needs holds something else:\n"
                       (apply str (map #(str "  " (:path %) " " (:reason %) "\n") refused))
                       "Move each away, then run install again."))
          (let [instructions (plan/loading-instructions (get-in at [:extension :path]))]
            (if dry-run?
              {:stdout (str (lines-str (cons dry-run-note (map plan/describe-install-step steps)))
                            "\n" instructions)
               :stderr ""
               :status (:success out/exit-codes)}
              (let [res (carry-out steps plan/describe-install-step (install-act files))]
                (if (nil? (:error res))
                  {:stdout (str (:done res) "\n" instructions)
                   :stderr ""
                   :status (:success out/exit-codes)}
                  (failed (:done res) (:error res)))))))))))

(defn- run-uninstall [dry-run? at io]
  (let [files (:files io)
        views (mapv (fn [pl]
                      {:place pl
                       :at ((:look-at files) (:path pl))})
                    (plan/place-list at))
        steps (plan/plan-uninstall views)]
    (if dry-run?
      {:stdout (lines-str (cons dry-run-note (map plan/describe-uninstall-step steps)))
       :stderr ""
       :status (:success out/exit-codes)}
      (let [res (carry-out steps plan/describe-uninstall-step (uninstall-act files))]
        (if (nil? (:error res))
          {:stdout (:done res)
           :stderr ""
           :status (:success out/exit-codes)}
          (failed (:done res) (:error res)))))))

(defn run-setup
  "Executes `install` or `uninstall` using `usage-text-fn` for usage errors."
  [command io usage-text-fn]
  (let [cmd-name (:command command)]
    (if (not= "darwin" (:platform io))
      (failed "" (str cmd-name " works only on macOS, and this is " (:platform io)))
      (let [at (plan/places (:env io))]
        (if-not (get at "ok")
          {:stdout ""
           :stderr (usage-text-fn (get at "error") cmd-name)
           :status (:usage out/exit-codes)}
          (try
            (if (= "install" cmd-name)
              (run-install (:dry-run command) (get at "value") io)
              (run-uninstall (:dry-run command) (get at "value") io))
            (catch Throwable t
              (failed "" (str cmd-name " failed: " (ex-msg t))))))))))
