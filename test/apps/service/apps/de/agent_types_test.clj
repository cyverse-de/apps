(ns apps.service.apps.de.agent-types-test
  "Agent tools run as interactive analyses wherever apps decides by tool or job type."
  (:require
   [apps.persistence.jobs :as jp]
   [apps.persistence.tools]
   [apps.service.apps.de.jobs]
   [apps.service.apps.de.limits :as limits]
   [clojure.test :refer [deftest is testing]]))

(deftest test-job-type-for-step
  (doseq [[tool-type job-type] [["agent" jp/interactive-job-type]
                                ["interactive" jp/interactive-job-type]
                                ["osg" jp/osg-job-type]
                                ["executable" jp/de-job-type]]]
    (testing tool-type
      (is (= job-type (#'apps.service.apps.de.jobs/job-type-for-step {:component {:type tool-type}}))))))

(deftest test-get-tool-type-name
  (doseq [[desc tool want] [["an agent stays an agent when marked interactive" {:type "agent" :interactive true} "agent"]
                            ["an interactive flag makes an interactive tool" {:type "executable" :interactive true} "interactive"]
                            ["an OSG image makes an OSG tool" {:type "executable" :container {:image {:osg_image_path "/p"}}} "osg"]
                            ["the type is used otherwise" {:type "executable"} "executable"]]]
    (testing desc
      (is (= want (#'apps.persistence.tools/get-tool-type-name tool))))))

(deftest test-agent-apps-share-the-vice-limit
  (let [vice-results [{:limitCheckID "CONCURRENT_VICE_ANALYSES" :reasonCodes ["ERR_LIMIT_REACHED"]}]]
    (with-redefs [limits/load-concurrent-vice-analysis-limit-check-results (constantly vice-results)]
      (let [results (limits/load-limit-check-results {})]
        (testing "an agent app is refused at the concurrent VICE limit"
          (is (= {:canRun false :results vice-results}
                 (limits/format-app-limit-check-results results {:job_types ["agent"]}))))
        (testing "a DE app has no limit check"
          (is (= {:canRun true :results []}
                 (limits/format-app-limit-check-results results {:job_types ["executable"]}))))))))
