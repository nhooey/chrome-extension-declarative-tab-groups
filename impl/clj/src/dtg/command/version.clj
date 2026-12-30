(ns dtg.command.version
  "Package version reported by `--version` and `status`."
  (:require [dtg.host.spec :refer [inline-package-version]]))

(set! *warn-on-reflection* true)

(def ^String version (inline-package-version))
