(ns apps.clients.vice-test
  (:require
   [apps.clients.vice :as vice]
   [clj-http.client :as http]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

(def ^:private image "harbor.cyverse.org/vice/agent:1.0")

(defn- check-with-response
  "Calls check-agent-image against a stubbed app-exposer response, returning the result or the thrown error map, and
   the request that was sent."
  [response]
  (let [request (atom nil)
        result  (with-redefs [http/post (fn [url opts] (reset! request [url opts]) response)]
                  (try+
                   (vice/check-agent-image image nil)
                   (catch map? e {:error e})))]
    [result @request]))

(deftest test-check-agent-image
  (testing "a passing check returns app-exposer's body"
    (let [body           {:image image :digest "sha256:abc" :working_directory "/home/agent"}
          [result [url opts]] (check-with-response {:status 200 :body body})]
      (is (= body result))
      (is (re-find #"/agent-images/check$" url))
      (is (= {:image image :working_directory ""} (:form-params opts)) "a missing working directory is sent empty")
      (is (pos? (:socket-timeout opts)))))

  (testing "a failed check is a bad request carrying app-exposer's message and error code"
    (let [[{err :error}] (check-with-response {:status 400
                                               :body   {:message    "the working directory doesn't match"
                                                        :error_code "ERR_WORKING_DIRECTORY_MISMATCH"}})]
      (is (= :clojure-commons.exception/bad-request (:type err)))
      (is (= "the working directory doesn't match" (:error err)))
      (is (= "ERR_WORKING_DIRECTORY_MISMATCH" (:image_error_code err)))))

  (testing "any other status is an internal error"
    (let [[{err :error}] (check-with-response {:status 502 :body {:message "the image registry couldn't be read"}})]
      (is (= :clojure-commons.exception/internal-system-error (:type err)))
      (is (= 502 (:status err))))))
