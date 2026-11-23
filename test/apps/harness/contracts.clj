(ns apps.harness.contracts
  "Response schemas for the Go services that the fakes stand in for. Clojure services share their schemas through
   common-swagger-api, but the Go services can't, so this namespace builds plumatic schemas from copies of their own
   Swagger specs, kept in test/contracts. The fakes validate their responses against these, so a fake can't drift
   from the real service without the endpoint tests noticing once the copy is refreshed.

   Refresh the copies whenever one of these services changes its API, then rerun the endpoint tests and review the
   diff:

     lein with-profile +test run -m apps.harness.contracts

   This downloads each spec from the head of the service's main branch and records the commit it came from in
   test/contracts/sources.edn. It also moves the de-database pin in that file to the head of de-database's main
   branch; apps.harness.db builds the test database from the migrations at that commit."
  (:require
   [cheshire.core :as json]
   [clj-http.client :as http]
   [clj-yaml.core :as yaml]
   [clojure.java.io :as io]
   [clojure.pprint :refer [pprint]]
   [clojure.string :as string]
   [schema.core :as s])
  (:import
   (java.time OffsetDateTime)))

(def ^:private contracts-dir "test/contracts")

(def ^:private sources
  "The services whose specs are copied, keyed by the name used in `definition`. The spec is stored under the same
   path it has in the service's repository."
  {:permissions {:repo "cyverse-de/permissions" :path "swagger.yml"}
   :analyses    {:repo "cyverse-de/analyses" :path "docs/swagger.json"}})

(def ^:private migrations-source
  "Where the test database's migrations come from. Only the commit is recorded here; apps.harness.db downloads the
   migrations themselves when it first needs them."
  {:repo "cyverse-de/de-database" :path "migrations"})

(defn- spec-file [{:keys [repo path]}]
  (io/file contracts-dir (last (string/split repo #"/")) path))

(def ^:private spec
  (memoize
   (fn [service]
     (let [f    (spec-file (sources service))
           text (slurp f)]
       (if (string/ends-with? (.getName f) ".json")
         (json/decode text true)
         (yaml/parse-string text))))))

;; ---------------------------------------------------------------------------------------------------------------
;; Swagger to plumatic schema
;;
;; Only the subset of Swagger 2.0 that these specs use is supported; anything else fails loudly so that a spec update
;; can't silently weaken a check. An object that declares properties is closed unless it also declares
;; additionalProperties: the schemas are only used to check the fakes' own responses, so an unexpected key means a
;; mistake in the fake. An object that declares neither is free-form, as it is in Swagger.
;; ---------------------------------------------------------------------------------------------------------------

(declare ->schema)

(defn- ref-name [ref]
  (keyword (string/replace-first ref "#/definitions/" "")))

(defn- parses? [parse]
  (fn [value]
    (try (some? (parse value))
         (catch Exception _ false))))

(def ^:private string-formats
  "The string formats that are checked. Other formats are accepted as plain strings."
  {"uuid"      (s/constrained s/Str (parses? parse-uuid) 'uuid)
   "date-time" (s/constrained s/Str (parses? #(OffsetDateTime/parse %)) 'date-time)})

(defn- string-schema [{:keys [enum minLength maxLength format]}]
  (cond
    enum                     (apply s/enum enum)
    (or minLength maxLength) (s/constrained s/Str
                                            #(<= (or minLength 0) (count %) (or maxLength Integer/MAX_VALUE))
                                            (symbol (str "length-between-" (or minLength 0) "-and-" maxLength)))
    :else                    (string-formats format s/Str)))

(defn- object-schema [defs seen {:keys [properties required additionalProperties]}]
  (let [required? (set (map keyword required))
        extra     (if (and (nil? properties) (nil? additionalProperties)) true additionalProperties)]
    (cond-> (into {} (for [[k v] properties]
                       [(if (required? (keyword k)) (keyword k) (s/optional-key (keyword k)))
                        (->schema defs seen v)]))
      extra (assoc s/Keyword (if (map? extra) (->schema defs seen extra) s/Any)))))

(defn- ref-schema
  "Resolves a reference. `seen` maps each definition that is currently being converted to a promise of its schema,
   so a definition that refers back to itself becomes a recursive schema instead of an endless expansion."
  [defs seen $ref]
  (let [k (ref-name $ref)]
    (if-let [pending (seen k)]
      (s/recursive pending)
      (let [pending (promise)]
        (deliver pending (->schema defs (assoc seen k pending)
                                   (or (defs k) (throw (ex-info (str "undefined reference: " $ref) {:ref $ref})))))
        @pending))))

(defn- ->schema [defs seen {:keys [$ref type items x-nullable] :as node}]
  (cond
    x-nullable         (s/maybe (->schema defs seen (dissoc node :x-nullable)))
    $ref               (ref-schema defs seen $ref)
    (empty? node)      s/Any
    (= type "object")  (object-schema defs seen node)
    (= type "array")   [(->schema defs seen items)]
    (= type "string")  (string-schema node)
    (= type "integer") s/Int
    (= type "number")  s/Num
    (= type "boolean") s/Bool
    :else              (throw (ex-info "unsupported Swagger schema" {:node node}))))

(defn- definition-schema [defs definition-name]
  (when (defs (keyword definition-name))
    (ref-schema defs {} (str "#/definitions/" definition-name))))

(defn definition
  "Returns the plumatic schema for a definition in a service's Swagger spec, e.g. (definition :permissions
   \"permission_list\")."
  [service definition-name]
  (or (definition-schema (:definitions (spec service)) definition-name)
      (throw (ex-info (str "no definition named " definition-name " in the " (name service) " spec")
                      {:service service :definition definition-name}))))

;; ---------------------------------------------------------------------------------------------------------------
;; Refreshing the copies
;; ---------------------------------------------------------------------------------------------------------------

(defn- head-commit [repo]
  (get-in (http/get (str "https://api.github.com/repos/" repo "/commits/main") {:as :json}) [:body :sha]))

(defn- pin-migrations []
  (let [sha (head-commit (:repo migrations-source))]
    (println "pinned" (:repo migrations-source) "at" sha)
    (assoc migrations-source :commit sha)))

(defn update-specs!
  "Downloads the current spec of every service in `sources`, records the commit each one came from, and pins the
   de-database migrations to the head of that repository's main branch."
  []
  (let [commits (into (sorted-map :de-database (pin-migrations))
                      (for [[service {:keys [repo path] :as source}] sources]
                        (let [sha (head-commit repo)
                              f   (spec-file source)]
                          (io/make-parents f)
                          (spit f (:body (http/get (str "https://raw.githubusercontent.com/" repo "/" sha "/" path))))
                          (println "updated" (.getPath f) "from" repo "at" sha)
                          [service (assoc source :commit sha)])))]
    (with-open [w (io/writer (io/file contracts-dir "sources.edn"))]
      (binding [*out* w] (pprint commits)))))

(defn -main [& _]
  (update-specs!)
  (shutdown-agents))
