(ns apps.service.apps.jobs-test
  (:require
   [apps.persistence.jobs :as jp]
   [apps.service.apps.jobs :as jobs]
   [clojure.test :refer [deftest is testing]]))

(deftest test-determine-batch-status
  (doseq [[desc child-statuses expected]
          [["every child finished"             ["Completed" "Failed"]    "Completed"]
           ["a child running"                  ["Running" "Submitted"]   "Running"]
           ["a child suspended"                ["Suspended" "Completed"] "Running"]
           ["every unfinished child suspended" ["Suspended" "Suspended"] "Running"]
           ["no child started"                 ["Submitted" "Idle"]      "Submitted"]]]
    (testing desc
      (with-redefs [jp/list-child-jobs (constantly (map #(hash-map :status %) child-statuses))]
        (is (= expected (#'jobs/determine-batch-status {:id "batch"})))))))
