(ns apps.service.apps-test
  (:require
   [apps.persistence.jobs :as jp]
   [apps.service.apps :as apps]
   [apps.service.apps.jobs :as jobs]
   [clojure.test :refer [deftest is testing]]))

(def ^:private submission
  {:name "job" :config {:step1_secret "hunter2" :step1_plain "visible"} :job_config {:step1_secret "hunter2"}})

(deftest test-redact-submission-for-log
  (testing "the raw submission is redacted before it's logged"
    (with-redefs [jp/redact-submission (fn [s] (update s :config dissoc :step1_secret))]
      (is (= {:step1_plain "visible"} (:config (#'apps/redact-submission-for-log submission))))))
  (testing "if the sensitive params can't be looked up, no parameter values are logged at all"
    (with-redefs [jp/redact-submission (fn [_] (throw (Exception. "no such app")))]
      (is (= {:name "job"} (#'apps/redact-submission-for-log submission))))))

(deftest test-stale-suspension-update
  (doseq [[desc new-status old-status sent-on applied-at stale?]
          [["nothing propagated yet"                       "Running"   "Suspended" 100 nil false]
           ["a resume sent after the last update"          "Running"   "Suspended" 300 200 false]
           ["a resume sent before the last update"         "Running"   "Suspended" 100 200 true]
           ["a suspension sent before the last update"     "Suspended" "Running"   100 200 true]
           ["a forward change sent before the last update" "Completed" "Suspended" 100 200 false]]]
    (testing desc
      (is (= stale? (apps/stale-suspension-update? new-status old-status sent-on applied-at))))))

(deftest test-apply-status-updates
  (let [run (fn [initial-status updates applied-at]
              (let [statuses (atom {:step initial-status :job initial-status})
                    calls    (atom [])]
                (with-redefs [jobs/update-job-status       (fn [_ job-step job _ status _]
                                                             (swap! calls conj [(:status job) status])
                                                             (swap! statuses assoc :step status :job status)
                                                             (assoc job-step :status status))
                              jp/get-job-by-id             (fn [_] {:status (:job @statuses)})
                              jp/record-suspension-change (constantly nil)]
                  (apps/apply-status-updates nil
                                             {:job-step {:status initial-status}
                                              :job      {:id "j1" :status initial-status}}
                                             updates
                                             applied-at))
                @calls))]
    (testing "each update sees the job status the previous one left"
      (is (= [["Running" "Suspended"] ["Suspended" "Running"]]
             (run "Running" [{:status "Suspended" :sent_on 100} {:status "Running" :sent_on 200}] nil))))
    (testing "a resume older than the last propagated update is skipped"
      (is (empty? (run "Suspended" [{:status "Running" :sent_on 100}] 200))))
    (testing "an update that doesn't move the status forward is skipped"
      (is (empty? (run "Running" [{:status "Submitted" :sent_on 300}] 200))))))
