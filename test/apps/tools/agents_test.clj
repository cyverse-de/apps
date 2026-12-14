(ns apps.tools.agents-test
  (:require
   [apps.clients.vice :as vice]
   [apps.containers :as containers]
   [apps.persistence.tools :as persistence]
   [apps.tools.agents :as agents]
   [clojure.test :refer [deftest is testing]]
   [slingshot.slingshot :refer [try+]]))

;; None of these tests reach app-exposer or the database: the check and every query are redefined.

(def ^:private digest "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")

(def ^:private image {:name "harbor.cyverse.org/vice/agent" :tag "1.0"})

(defn- check-stub
  "Records the check's arguments and answers with the digest and image-dir, or the requested directory if given."
  [calls image-dir]
  (fn [image-ref working-directory]
    (swap! calls conj [image-ref working-directory])
    {:image             image-ref
     :digest            digest
     :working_directory (if (seq working-directory) working-directory image-dir)}))

(defn- prepare
  "Runs prepare-tool with the check stubbed, returning the prepared tool and the check's calls."
  [tool current-tool & {:keys [stored-container stored-digest image-dir] :or {image-dir "/home/agent"}}]
  (let [calls (atom [])]
    (with-redefs [vice/check-agent-image                (check-stub calls image-dir)
                  containers/tool-container-info       (constantly stored-container)
                  persistence/get-container-image-digest (constantly stored-digest)]
      {:tool  (agents/prepare-tool tool current-tool)
       :calls @calls})))

(defn- error-of
  [f]
  (try+
   (f)
   nil
   (catch map? e e)))

(deftest test-prepare-tool
  (testing "a tool that isn't an agent passes through without a check"
    (let [tool {:type "interactive" :container {:image image}}
          {prepared :tool calls :calls} (prepare tool nil)]
      (is (= tool prepared))
      (is (empty? calls))))

  (testing "a new agent tool is pinned and made interactive"
    (let [{prepared :tool calls :calls} (prepare {:type      "agent"
                                                  :container {:image image :working_directory "/home/agent"}}
                                                 nil)]
      (is (= [["harbor.cyverse.org/vice/agent:1.0" "/home/agent"]] calls))
      (is (= digest (:container_image_digest prepared)))
      (is (true? (:interactive prepared)))
      (is (= "agent" (:type prepared)))))

  (testing "an agent tool without a working directory takes the image's"
    (let [{prepared :tool} (prepare {:type "agent" :container {:image image}} nil :image-dir "/home/nonroot")]
      (is (= "/home/nonroot" (get-in prepared [:container :working_directory])))))

  (testing "an untagged image is checked as latest"
    (let [{calls :calls} (prepare {:type "agent" :container {:image (dissoc image :tag)}} nil)]
      (is (= "harbor.cyverse.org/vice/agent:latest" (ffirst calls)))))

  (testing "an agent without a pinned digest keeps its type and re-checks its stored container"
    (let [stored {:image image :working_directory "/home/agent"}
          {prepared :tool calls :calls} (prepare {:id "t1" :interactive true}
                                                 {:id "t1" :type "agent"}
                                                 :stored-container stored)]
      (is (= [["harbor.cyverse.org/vice/agent:1.0" "/home/agent"]] calls))
      (is (= "agent" (:type prepared)))
      (is (nil? (:container prepared)) "the stored container isn't re-saved")
      (is (nil? (::agents/stored-working-directory prepared)) "an unchanged directory needs no update")))

  (testing "a stored container without a working directory gets the image's recorded"
    (let [{prepared :tool} (prepare {:id "t1"}
                                    {:id "t1" :type "agent"}
                                    :stored-container {:image image})]
      (is (= "/home/agent" (::agents/stored-working-directory prepared)))))

  (testing "a tool changed to an agent is checked"
    (let [{prepared :tool} (prepare {:id "t1" :type "agent"}
                                    {:id "t1" :type "interactive"}
                                    :stored-container {:image image :working_directory "/home/agent"})]
      (is (= digest (:container_image_digest prepared))))))

(deftest test-prepare-tool-skips-unchanged-agents
  (let [stored {:image image :working_directory "/home/agent"}]
    (doseq [[desc tool checked?]
            [["no container in the save" {:id "t1"} false]
             ["the same image and working directory" {:id "t1" :container stored} false]
             ["a new tag" {:id "t1" :container (assoc-in stored [:image :tag] "2.0")} true]
             ["a new image" {:id "t1" :container (assoc-in stored [:image :name] "harbor.cyverse.org/vice/other")} true]
             ["a new working directory" {:id "t1" :container (assoc stored :working_directory "/app")} true]]]
      (testing desc
        (let [{prepared :tool calls :calls} (prepare tool
                                                     {:id "t1" :type "agent"}
                                                     :stored-container stored
                                                     :stored-digest digest)]
          (is (= checked? (boolean (seq calls))))
          (is (= "agent" (:type prepared)))
          (is (= checked? (contains? prepared :container_image_digest))
              "an unchanged agent keeps its stored digest"))))))

(deftest test-prepare-tool-rejects-unusable-containers
  (doseq [[desc container] [["no container" nil]
                            ["no image name" {:image {:tag "1.0"}}]
                            ["an OSG image" {:image (assoc image :osg_image_path "/cvmfs/agent")}]]]
    (testing desc
      (let [calls (atom [])
            err   (with-redefs [vice/check-agent-image          (check-stub calls "/home/agent")
                                containers/tool-container-info (constantly nil)]
                    (error-of #(agents/prepare-tool {:type "agent" :container container} nil)))]
        (is (= :clojure-commons.exception/bad-request (:type err)))
        (is (empty? @calls) "the image isn't checked")))))

(deftest test-finish-save
  (let [run (fn [tool current-tool]
              (let [calls (atom [])]
                (with-redefs [containers/set-working-directory        (fn [id dir] (swap! calls conj [:dir id dir]))
                              persistence/clear-container-image-digest (fn [id] (swap! calls conj [:clear id]))]
                  (agents/finish-save "t1" tool current-tool))
                @calls))]
    (testing "an agent changed to another type loses its digest"
      (is (= [[:clear "t1"]] (run {:type "interactive"} {:type "agent"}))))
    (testing "an agent saved without a type keeps its digest"
      (is (empty? (run {} {:type "agent"}))))
    (testing "a tool that was never an agent isn't touched"
      (is (empty? (run {:type "executable"} {:type "interactive"}))))
    (testing "a new tool isn't touched"
      (is (empty? (run {:type "interactive"} nil))))
    (testing "a working directory resolved for a stored container is recorded"
      (is (= [[:dir "t1" "/home/agent"]]
             (run {:type "agent" ::agents/stored-working-directory "/home/agent"} {:type "agent"}))))))
