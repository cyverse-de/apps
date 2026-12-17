(ns apps.harness.contracts-test
  (:require
   [apps.harness.contracts :as contracts]
   [clojure.test :refer [deftest is testing]]
   [schema.core :as s]))

(def ^:private defs
  {:thing {:type       "object"
           :required   ["id"]
           :properties {:id      {:type "string" :format "uuid"}
                        :created {:type "string" :format "date-time"}
                        :note    {:type "string" :x-nullable true}
                        :extra   {:type "object"}
                        :details {:type "object" :additionalProperties {}}}}
   :tree  {:type       "object"
           :required   ["name"]
           :properties {:name     {:type "string"}
                        :children {:type "array" :items {:$ref "#/definitions/tree"}}}}})

(defn- valid? [definition-name value]
  (nil? (s/check (#'contracts/definition-schema defs definition-name) value)))

(deftest swagger-definitions-become-schemas
  (let [id (str (random-uuid))]
    (testing "objects with declared properties are closed"
      (is (valid? "thing" {:id id}))
      (is (not (valid? "thing" {:id id :unexpected 1})))
      (is (not (valid? "thing" {}))))

    (testing "objects without declared properties are free-form"
      (is (valid? "thing" {:id id :extra {:anything [1 2]} :details {:reason "x" :count 2}})))

    (testing "string formats are checked"
      (is (not (valid? "thing" {:id "not-a-uuid"})))
      (is (valid? "thing" {:id id :created "2026-01-02T03:04:05.678Z"}))
      (is (not (valid? "thing" {:id id :created "yesterday"}))))

    (testing "x-nullable fields accept nil"
      (is (valid? "thing" {:id id :note nil}))
      (is (valid? "thing" {:id id :note "text"}))
      (is (not (valid? "thing" {:id id :created nil}))))))

(deftest self-referencing-definitions
  (is (valid? "tree" {:name "root" :children [{:name "leaf" :children []}]}))
  (is (not (valid? "tree" {:name "root" :children [{:children []}]}))))

(deftest unknown-definitions
  (is (nil? (#'contracts/definition-schema defs "missing"))))
