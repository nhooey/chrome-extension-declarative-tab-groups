(ns dtg.command.discover
  "Live `AF_UNIX` host socket discovery and stale-socket pruning under
  `${XDG_STATE_HOME:-$HOME/.local/state}/declarative-tab-groups/hosts/`."
  (:require [dtg.host.socket-path :as sp]
            [dtg.host.unix-fs :as ufs]
            [dtg.protocol :as proto])
  (:import [java.nio.file NoSuchFileException]))

(set! *warn-on-reflection* true)

(def ^:private ^:const probe-timeout-ms 1000)

(defn- prune-if-socket! [^String path-str]
  (try
    (when (:socket? (ufs/lstat-unix path-str))
      (ufs/delete-if-exists! path-str))
    (catch Throwable _
      nil)))

(defn discover-live-hosts
  "Discovers live native-messaging host sockets, pruning stale sockets that
  refuse connections (`ConnectException: Connection refused`)."
  [env]
  (let [folder-res (sp/hosts-folder env)]
    (if-not (get folder-res "ok")
      folder-res
      (let [^String folder (get folder-res "value")
            entries-res (try
                          {:ok true :entries (ufs/list-dir-names folder)}
                          (catch NoSuchFileException _
                            {:ok true :entries []})
                          (catch Throwable t
                            {:ok false
                             :error (str "cannot read " folder ": "
                                         (or (.getMessage t) (str (class t))))}))]
        (if-not (:ok entries-res)
          (proto/fail (:error entries-res))
          (let [candidates (into []
                                 (keep (fn [entry]
                                         (when-let [parsed (sp/parse-instance-socket-name entry)]
                                           (assoc parsed "path" (sp/join-path folder entry)))))
                                 (:entries entries-res))
                probed (mapv (fn [cand]
                               {:candidate cand
                                :status (ufs/probe-unix-socket (get cand "path")
                                                               probe-timeout-ms
                                                               :alive
                                                               :other)})
                             candidates)]
            (doseq [{:keys [candidate status]} probed
                    :when (= status :refused)]
              (prune-if-socket! (get candidate "path")))
            (proto/succeed
             (into []
                   (keep (fn [{:keys [candidate status]}]
                           (when (= status :alive)
                             candidate)))
                   probed))))))))
