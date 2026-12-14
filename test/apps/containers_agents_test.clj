(ns apps.containers-agents-test
  (:require
   [apps.containers :as containers]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;; No database: the image lookup and the agent-tool check are redefined.

(def ^:private stored-image {:name "harbor.cyverse.org/vice/agent" :tag "1.0" :url "https://example" :osg_image_path nil})

(deftest test-validate-agent-image-identity-unchanged
  (doseq [[desc update-info used-by-agents? refused?]
          [["a new tag on an agent image"         {:tag "2.0"}                                true  true]
           ["a new name on an agent image"        {:name "harbor.cyverse.org/vice/other"}     true  true]
           ["an OSG path on an agent image"       {:osg_image_path "/cvmfs/agent"}            true  true]
           ["a new URL on an agent image"         {:url "https://elsewhere"}                  true  false]
           ["the same name and tag"               {:name (:name stored-image) :tag "1.0"}     true  false]
           ["a blank OSG path matching none"      {:osg_image_path ""}                        true  false]
           ["a new tag on an image agents don't use" {:tag "2.0"}                             false false]]]
    (testing desc
      (with-redefs [containers/public-image-info         (constantly stored-image)
                    containers/image-used-by-agent-tools? (constantly used-by-agents?)]
        (is (= refused?
               (try+
                (#'containers/validate-agent-image-identity-unchanged "image-1" update-info)
                false
                (catch [:type :clojure-commons.exception/bad-request] _ true))))))))
