(ns apps.tools.agents
  "Checks and pins the image of an agent tool when the tool is saved. An agent runs its image by digest, in its image's
   WORKDIR, so both are settled here rather than at launch."
  (:require
   [apps.clients.vice :as vice]
   [apps.constants :as c]
   [apps.containers :as containers]
   [apps.persistence.tools :as persistence]
   [clojure-commons.exception-util :as cxu]
   [clojure.string :as string]))

(defn- effective-type
  "The tool's type after the save: the requested type, else the stored one."
  [tool current-tool]
  (or (:type tool) (:type current-tool)))

(defn- image-reference
  [{:keys [name tag]}]
  (str name ":" (if (string/blank? tag) "latest" tag)))

(defn- validate-agent-container
  [{:keys [image]}]
  (when (string/blank? (:name image))
    (cxu/bad-request "An agent tool needs a container image."))
  (when-not (string/blank? (:osg_image_path image))
    (cxu/bad-request "An agent tool can't use an OSG image.")))

(defn- container-unchanged?
  "Whether a save leaves an agent's image and working directory as stored, so the digest pinned for them still holds."
  [container stored-container]
  (or (nil? container)
      (and (= (image-reference (:image container)) (image-reference (:image stored-container)))
           (= (:working_directory container) (:working_directory stored-container)))))

(defn prepare-tool
  "Prepares a tool for saving. current-tool is the stored tool, or nil for a new one. An agent tool's image is checked
   with app-exposer, which pins its digest and fills in a missing working directory from the image, whenever the save
   makes a tool an agent or changes an agent's image or working directory. Other tools pass through unchanged. Call
   finish-save inside the save transaction afterwards."
  [tool current-tool]
  (if-not (= c/agent-tool-type (effective-type tool current-tool))
    tool
    (let [stored-container (when current-tool (containers/tool-container-info (:id current-tool)))
          container        (or (:container tool) stored-container)]
      (validate-agent-container container)
      (if (and (= c/agent-tool-type (:type current-tool))
               (persistence/get-container-image-digest (:id current-tool))
               (container-unchanged? (:container tool) stored-container))
        (assoc tool :type c/agent-tool-type :interactive true)
        (let [{:keys [digest working_directory]} (vice/check-agent-image (image-reference (:image container))
                                                                         (:working_directory container))]
          (cond-> (assoc tool
                         :type                   c/agent-tool-type
                         :interactive            true
                         :container_image_digest digest)
            (:container tool)
            (assoc-in [:container :working_directory] working_directory)

            (and (nil? (:container tool))
                 stored-container
                 (not= working_directory (:working_directory stored-container)))
            (assoc ::stored-working-directory working_directory)))))))

(defn finish-save
  "Completes the parts of a tool save that prepare-tool can't express in the tool itself: it records a working directory
   resolved from the image for a stored container, and clears the digest of an agent tool that changed type. Call it
   inside the save transaction, after the tool and its container are saved."
  [tool-id tool current-tool]
  (when-let [working-directory (::stored-working-directory tool)]
    (containers/set-working-directory tool-id working-directory))
  (when (and (= c/agent-tool-type (:type current-tool))
             (not= c/agent-tool-type (effective-type tool current-tool)))
    (persistence/clear-container-image-digest tool-id)))
