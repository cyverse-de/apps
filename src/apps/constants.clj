(ns apps.constants
  (:require [mescal.tapis-de-v3.constants :as c]))

(def de-system-id "de")
(def hpc-system-id c/hpc-system-id)
(def interactive-system-id "interactive")
(def osg-system-id "osg")

(def system-ids [de-system-id hpc-system-id interactive-system-id osg-system-id])

(def internal-app-integrator "Internal DE Tools")

(def executable-tool-type "executable")
(def internal-tool-type "internal")
(def interactive-tool-type "interactive")
(def osg-tool-type "osg")
(def agent-tool-type "agent")

;; Tool types whose tools run as interactive (VICE-style) analyses.
(def interactive-tool-types #{interactive-tool-type agent-tool-type})

(defn interactive-tool-type?
  [tool-type]
  (contains? interactive-tool-types tool-type))
