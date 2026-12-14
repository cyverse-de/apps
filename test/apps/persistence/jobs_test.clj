(ns apps.persistence.jobs-test
  (:require
   [apps.persistence.jobs :as jp]
   [cheshire.core :as cheshire]
   [clojure.test :refer [deftest is testing]]
   [honey.sql :as hsql]))

;; None of these tests touch the database: every query save-job and redact-submission would run is redefined.

(def ^:private app-id "11111111-1111-1111-1111-111111111111")
(def ^:private version-id "22222222-2222-2222-2222-222222222222")

(def ^:private raw-submission
  {:system_id      "de"
   :app_id         app-id
   :app_version_id version-id
   :name           "job"
   :config         {:step1_secret "hunter2" :step1_plain "visible"}})

(defn- with-sensitive-params
  [sensitive-params f]
  (with-redefs [apps.persistence.app-metadata/get-sensitive-parameters (fn [_] sensitive-params)
                apps.persistence.app-listing/get-app-listing           (fn [_] {:version_id version-id})]
    (f)))

(deftest test-save-job-redacts-raw-submission
  (testing "save-job never stores a sensitive config value from the raw submission"
    (let [saved (atom nil)]
      (with-sensitive-params [{:step_id "step1" :id "secret" :is_sensitive true}]
        #(with-redefs [jp/job-type-id-from-system-id         (constantly 1)
                       apps.persistence.users/get-user-id    (constantly 1)
                       jp/save-job-with-submission           (fn [_ submission] (reset! saved submission))]
           (jp/save-job {:system_id "de" :username "test" :app_id app-id :app_version_id version-id}
                        raw-submission)))
      (let [stored (cheshire/decode @saved true)]
        (is (not (contains? (:config stored) :step1_secret)) "The sensitive value must not be persisted")
        (is (not (re-find #"hunter2" @saved)))
        (is (= "visible" (get-in stored [:config :step1_plain])))))))

(deftest test-redact-submission-uses-latest-version-without-version-id
  (testing "the latest app version's params are used when the submission has no app_version_id"
    (let [looked-up (atom nil)]
      (with-redefs [apps.persistence.app-metadata/get-sensitive-parameters
                    (fn [v] (reset! looked-up v) [{:step_id "step1" :id "secret" :is_sensitive true}])
                    apps.persistence.app-listing/get-app-listing (fn [_] {:version_id version-id})]
        (is (= {:step1_plain "visible"}
               (:config (jp/redact-submission (dissoc raw-submission :app_version_id))))))
      (is (= version-id @looked-up)))))

(deftest test-redact-submission-non-de-apps
  (testing "submissions for apps outside the DE are left alone and don't hit the DE's app tables"
    (with-redefs [apps.persistence.app-metadata/get-sensitive-parameters
                  (fn [_] (throw (AssertionError. "should not be called")))]
      (let [submission (assoc raw-submission :system_id "tapis" :app_id "some-tapis-app-1.0")]
        (is (= submission (jp/redact-submission submission)))))))

(deftest test-status-follows
  (doseq [[desc new-status old-status expected]
          [["statuses move forward"                    "Running"   "Submitted" true]
           ["statuses don't move backward"             "Submitted" "Running"   false]
           ["a running analysis can be suspended"      "Suspended" "Running"   true]
           ["a suspended analysis can be resumed"      "Running"   "Suspended" true]
           ["a repeated suspension changes nothing"    "Suspended" "Suspended" false]
           ["a suspended analysis can finish"          "Completed" "Suspended" true]
           ["a finished analysis can't be suspended"   "Suspended" "Completed" false]
           ["a submitted analysis can be suspended"    "Suspended" "Submitted" true]
           ["a suspension can't move back to submitted" "Submitted" "Suspended" false]]]
    (testing desc
      (is (= expected (boolean (jp/status-follows? new-status old-status)))))))

(deftest test-active
  (doseq [[status expected] [["Running" true] ["Suspended" true] ["Submitted" false] ["Completed" false]]]
    (testing status
      (is (= expected (jp/active? status))))))

(deftest test-suspension-change
  (doseq [[old-status new-status expected]
          [["Running"   "Suspended" :suspend]
           ["Submitted" "Suspended" :suspend]
           ["Suspended" "Running"   :resume]
           ["Suspended" "Canceled"  :end]
           ["Suspended" "Completed" :end]
           ["Suspended" "Failed"    :end]
           ["Running"   "Completed" nil]
           ["Submitted" "Running"   nil]
           ["Suspended" "Suspended" nil]]]
    (testing (str old-status " -> " new-status)
      (is (= expected (jp/suspension-change old-status new-status))))))

(deftest test-suspension-update-dsl
  (let [dsl  #'jp/suspension-update-dsl
        at   (java.sql.Timestamp. 0)
        sql  (fn [change] (first (hsql/format (dsl "job-1" change at))))]
    (testing "a suspension pauses only a time limit that hasn't passed"
      (is (re-find #"time_limit_remaining = CASE WHEN planned_end_date > CAST\(\? AS TIMESTAMP\)" (sql :suspend)))
      (is (re-find #"suspended_at IS NULL" (sql :suspend)) "an analysis already suspended keeps its start"))
    (testing "a suspension before the clock starts keeps the whole time limit"
      (is (re-find #"WHEN planned_end_date IS NULL THEN CAST\(\? AS INTERVAL\) \* COALESCE\(initial_time_limit_seconds, \(SELECT SUM"
                   (sql :suspend))))
    (testing "a resume restarts the clock with the time that was left"
      (is (re-find #"planned_end_date = COALESCE\(CAST\(\? AS TIMESTAMP\) \+ time_limit_remaining, planned_end_date\)"
                   (sql :resume)))
      (is (re-find #"suspended_duration = suspended_duration \+ GREATEST" (sql :resume))))
    (testing "finishing while suspended counts the suspension but leaves the end date alone"
      (is (not (re-find #"planned_end_date" (sql :end))))
      (is (re-find #"suspended_duration = suspended_duration \+ GREATEST" (sql :end))))))
