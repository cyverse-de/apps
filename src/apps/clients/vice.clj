(ns apps.clients.vice
  (:require
   [apps.util.config :as cfg]
   [cemerick.url :as curl]
   [clj-http.client :as http]
   [clojure-commons.exception-util :as cxu]))

(defn- app-exposer-url
  [& components]
  (str (apply curl/url (cfg/app-exposer-base-url) components)))

(defn stop-job
  [uuid]
  (http/post (app-exposer-url "vice" uuid "save-and-exit")
             {:throw-exceptions false
              :as               :json}))

(defn submit-job
  [job]
  (http/post (app-exposer-url "vice" "launch")
             {:content-type :json
              :form-params  job}))

(defn update-permissions
  "Pushes an updated list of allowed users to app-exposer, which routes the update to the operator managing the
   analysis."
  [analysis-id allowed-users]
  (http/put (app-exposer-url "vice" analysis-id "permissions")
            {:content-type :json
             :form-params  {:allowedUsers allowed-users}
             :as           :json}))

;; app-exposer may make two Harbor calls of up to 30 seconds each for one check.
(def ^:private agent-image-check-timeout-ms 65000)

(defn check-agent-image
  "Asks app-exposer to check an agent tool's image and returns the image, its digest and the working directory. An
   empty working directory takes the image's WORKDIR. A failed check is a bad request carrying app-exposer's message,
   with its error code in image_error_code."
  [image working-directory]
  (let [{:keys [status body]} (http/post (app-exposer-url "agent-images" "check")
                                         {:content-type       :json
                                          :form-params        {:image             image
                                                               :working_directory (or working-directory "")}
                                          :as                 :json
                                          :coerce             :always
                                          :throw-exceptions   false
                                          :connection-timeout 5000
                                          :socket-timeout     agent-image-check-timeout-ms})]
    (case status
      200 body
      400 (cxu/bad-request (or (:message body) "the agent image failed its check")
                           :image_error_code (:error_code body)
                           :image image)
      (cxu/internal-system-error "app-exposer couldn't check the agent image; app-exposer or the image registry may be unavailable"
                                 :status status
                                 :image image))))
