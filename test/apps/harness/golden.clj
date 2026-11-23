(ns apps.harness.golden
  "Golden-file comparisons for large response bodies. Values that legitimately change from run to run (UUIDs,
   timestamps, the random suffixes from apps.harness.system/unique-name) are replaced with stable placeholders, and
   the result is compared with a checked-in EDN file.

   When a response is supposed to change, regenerate the files and review the diff:

     UPDATE_GOLDEN=1 lein test :endpoint

   The same command creates the file for a new test. Without UPDATE_GOLDEN a missing file is a failure, so a renamed,
   mistyped, or uncommitted golden file can't pass by being compared with itself."
  (:require
   [clojure.edn :as edn]
   [clojure.java.io :as io]
   [clojure.pprint :refer [pprint]]
   [clojure.string :as string]
   [clojure.walk :as walk]))

(def ^:private golden-dir "test/golden")

(def ^:private uuid-re #"(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
(def ^:private timestamp-re #"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?Z")
(def ^:private unique-suffix-re #"-[0-9a-f]{8}\b")

(defn- sorted
  "Converts every map to a sorted map so that the placeholder numbering and the file contents are deterministic."
  [x]
  (walk/postwalk #(if (map? %) (into (sorted-map) %) %) x))

(defn normalize
  "Replaces volatile values with placeholders. Each distinct UUID gets its own numbered placeholder, so the golden
   file still shows which fields refer to the same entity."
  [body]
  (let [ids (atom {})
        id  (fn [u] (or (@ids u) ((swap! ids assoc u (str "<uuid-" (inc (count @ids)) ">")) u)))]
    (walk/prewalk (fn [x]
                    (if (string? x)
                      (as-> x s
                        (string/replace s timestamp-re "<timestamp>")
                        (reduce (fn [s u] (string/replace s u (id u))) s (distinct (re-seq uuid-re s)))
                        (string/replace s unique-suffix-re "-<unique>"))
                      x))
                  (sorted body))))

(defn- golden-file [name]
  (io/file golden-dir (str name ".edn")))

(defn- write! [f data]
  (io/make-parents f)
  (with-open [w (io/writer f)]
    (binding [*out* w] (pprint data))))

(defn- update?
  "True when UPDATE_GOLDEN is set to something other than an explicit \"off\" value."
  []
  (not (contains? #{"" "0" "false" "no"} (string/lower-case (or (System/getenv "UPDATE_GOLDEN") "")))))

(defn check
  "Returns [expected actual] for use in an `is` form. With UPDATE_GOLDEN set, the golden file is first rewritten from
   the response, so the comparison passes; review and commit the result like any other change. Otherwise a missing
   golden file is an error."
  [name body]
  (let [f      (golden-file name)
        actual (normalize body)]
    (cond
      (update?)         (write! f actual)
      (not (.exists f)) (throw (ex-info (str "Golden file " (.getPath f) " doesn't exist. If this is a new test, "
                                             "create the file with UPDATE_GOLDEN=1 lein test :endpoint and commit it.")
                                        {:file (.getPath f)})))
    [(edn/read-string (slurp f)) actual]))
