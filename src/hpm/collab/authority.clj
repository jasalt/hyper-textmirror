(ns hpm.collab.authority
  "Document authority: the single owner of a document's accepted state.

  A document is an atom holding
    {:epoch :schema-version :version :node :doc :log-base :log :requests ...}
  Every mutation happens in `submit!`/`compact!` under the atom's monitor and is
  published with one `reset!`, so watchers only ever see committed states.

  Steps are validated by the prosemirror-clj port (differentially tested against
  prosemirror-model/transform), then the resulting document is `check`ed and
  size-limited. A batch is all-or-nothing. Accepted steps are logged in their
  canonical re-serialized form, so client-supplied extra keys are never forwarded
  to other editors."
  (:require [clojure.string :as str]
            [pm.model.node :as node]
            [pm.schema.basic :as basic]
            [pm.transform :as t])
  (:import (java.security MessageDigest)
           (java.util HexFormat)))

(def defaults
  {:max-steps 1000
   :max-doc-size 5000000
   :max-requests 1000
   :schema-version 1})

;; ---- digests ---------------------------------------------------------------

(defn- canonical
  "Order-independent, number-normalized string form of JSON-ish data."
  [x]
  (cond
    (map? x) (str "{" (str/join "," (map (fn [[k v]] (str (pr-str (name k)) ":" (canonical v)))
                                         (sort-by (comp name key) x))) "}")
    (sequential? x) (str "[" (str/join "," (map canonical x)) "]")
    (and (number? x) (== x (Math/rint (double x)))) (str (long x))
    :else (pr-str x)))

(defn- digest [request]
  (let [s (canonical (select-keys request [:instance :user :epoch :version :schema-version :steps]))
        md (MessageDigest/getInstance "SHA-256")]
    (.formatHex (HexFormat/of) (.digest md (.getBytes ^String s "UTF-8")))))

;; ---- construction ----------------------------------------------------------

(defn- make-state [{:keys [doc schema epoch] :as opts}]
  (let [schema (or schema basic/schema)
        n (try (node/from-json schema doc)
               (catch Exception e (throw (ex-info (str "Invalid initial document: " (ex-message e)) {} e))))]
    (try (node/check n)
         (catch Exception e (throw (ex-info (str "Invalid initial document: " (ex-message e)) {} e))))
    (let [cfg (merge defaults (select-keys opts [:max-steps :max-doc-size :max-requests :schema-version :authorize]))]
      {:epoch (or epoch (str (random-uuid)))
       :schema-version (:schema-version cfg)
       :schema schema
       :config cfg
       :version 0
       :node n
       :doc (delay (node/to-json n))
       :log-base 0
       :log []
       :requests {}
       :request-order clojure.lang.PersistentQueue/EMPTY})))

(defn new-document
  "A document authority atom. Options: :doc (ProseMirror JSON, required), :schema,
  :epoch, :authorize (fn [user {:keys [epoch version]}] boolean), :max-steps,
  :max-doc-size, :max-requests, :schema-version."
  [opts]
  (atom (make-state opts)))

;; ---- reading ---------------------------------------------------------------

(defn snapshot
  "Committed state as plain data (no request table)."
  [d]
  (let [s @d]
    {:epoch (:epoch s) :schema-version (:schema-version s) :version (:version s)
     :doc @(:doc s) :log-base (:log-base s)}))

(defn head
  "Cheap change notification: epoch and version only. Rendering this instead of
  steps or the document keeps coalesced/dropped renders harmless."
  [d]
  (let [s @d] {:epoch (:epoch s) :version (:version s)}))

(defn steps-since
  "Steps from `version` to the head. `:gap` is :truncated if they were compacted
  away, or :future if `version` is beyond the head."
  [d version]
  (let [{:keys [log log-base] head :version} @d]
    (cond
      (> version head) {:from version :to head :steps [] :client-ids [] :gap :future}
      (< version log-base) {:from version :to head :steps [] :client-ids [] :gap :truncated}
      :else (let [entries (subvec log (- version log-base))]
              {:from version :to head
               :steps (mapv :step entries)
               :client-ids (mapv :client-id entries)}))))

;; ---- validation ------------------------------------------------------------

(defn- reject [msg] (throw (ex-info msg {::invalid true})))

(defn- guard-attr!
  "Upstream attr/docAttr steps silently accept attributes the node type does not
  declare. The authority must not let clients add arbitrary attributes."
  [step doc]
  (case (:step step)
    "attr" (when-let [n (node/node-at doc (:pos step))]
             (let [type (:type n)]
               (when-not (contains? (get-in type [:spec :attrs]) (keyword (:attr step)))
                 (reject (str "Unknown attribute " (:attr step) " on type " (:name type))))))
    "docAttr" (let [type (:type doc)]
                (when-not (contains? (get-in type [:spec :attrs]) (keyword (:attr step)))
                  (reject (str "Unknown attribute " (:attr step) " on type " (:name type)))))
    nil))

(defn- apply-batch
  "Validate and apply steps. Returns {:node :steps} (canonical step JSON), or
  throws an ex-info with ::invalid for any rejection."
  [{:keys [schema node config]} steps]
  (when (empty? steps) (reject "No steps in request"))
  (when (> (count steps) (:max-steps config))
    (reject (str "Too many steps: " (count steps) " > " (:max-steps config))))
  (loop [doc node todo (seq steps) i 0 out []]
    (if-not todo
      (do (try (node/check doc)
               (catch Exception e (reject (or (ex-message e) "Invalid document"))))
          (when (> (node/node-size doc) (:max-doc-size config))
            (reject (str "Document too large: " (node/node-size doc) " > " (:max-doc-size config))))
          {:node doc :steps out})
      (let [fail (fn [msg] (reject (str msg " (step " i ")")))
            step (try (t/step-from-json schema (first todo))
                      (catch Exception e (fail (or (ex-message e) (str (class e))))))
            _ (try (guard-attr! step doc)
                   (catch clojure.lang.ExceptionInfo e (if (::invalid (ex-data e)) (fail (ex-message e)) (throw e)))
                   (catch Exception e (fail (or (ex-message e) (str (class e))))))
            res (try (t/apply-step step doc)
                     (catch Exception e (fail (or (ex-message e) (str (class e))))))]
        (if (:failed res)
          (fail (:failed res))
          (recur (:doc res) (next todo) (inc i) (conj out (t/step-to-json step))))))))

;; ---- submit ----------------------------------------------------------------

(defn- remember
  "Record an outcome for idempotent retries, evicting the oldest beyond the bound."
  [state request-id dig outcome]
  (let [state (-> state
                  (assoc-in [:requests request-id] {:digest dig :outcome outcome})
                  (update :request-order conj request-id))
        limit (get-in state [:config :max-requests])]
    (loop [s state]
      (if (> (count (:requests s)) limit)
        (let [oldest (peek (:request-order s))]
          (recur (-> s (update :requests dissoc oldest) (update :request-order pop))))
        s))))

(defn submit!
  "Submit a batch: {:request-id :instance :user :epoch :version :steps [:schema-version]}.
  Returns an outcome map with :status of accepted, stale, invalid, forbidden,
  conflict or wrong-epoch."
  [d {:keys [request-id instance user epoch version steps] :as request}]
  (locking d
    (let [state @d
          dig (digest request)
          known (get-in state [:requests request-id])
          base {:request-id request-id}]
      (cond
        (and known (= dig (:digest known))) (:outcome known)
        known (assoc base :status "conflict")

        (when-let [authorize (get-in state [:config :authorize])]
          (not (authorize user (select-keys state [:epoch :version]))))
        (assoc base :status "forbidden")

        (or (not= epoch (:epoch state))
            (and (contains? request :schema-version)
                 (not= (:schema-version request) (:schema-version state))))
        (assoc base :status "wrong-epoch")

        (not= version (:version state))
        (let [out (assoc base :status "stale" :current (:version state))]
          (reset! d (remember state request-id dig out))
          out)

        :else
        (let [result (try (apply-batch state steps)
                          (catch clojure.lang.ExceptionInfo e
                            (if (::invalid (ex-data e)) {:invalid (ex-message e)} (throw e))))]
          (if-let [reason (:invalid result)]
            (let [out (assoc base :status "invalid" :reason reason :current (:version state))]
              (reset! d (remember state request-id dig out))
              out)
            (let [new-version (+ version (count (:steps result)))
                  out (assoc base :status "accepted" :from version :to new-version :current new-version)
                  n (:node result)
                  entries (mapv (fn [s] {:step s :client-id instance}) (:steps result))]
              (reset! d (-> state
                            (assoc :node n :doc (delay (node/to-json n)) :version new-version)
                            (update :log into entries)
                            (remember request-id dig out)))
              out)))))))

;; ---- compaction ------------------------------------------------------------

(defn compact!
  "Drop log entries below `new-base`. Clients behind it must resync."
  [d new-base]
  (locking d
    (let [{:keys [log-base log version] :as state} @d]
      (when-not (<= log-base new-base version)
        (throw (ex-info "Compaction base out of range" {:log-base log-base :new-base new-base :version version})))
      (reset! d (assoc state :log (subvec log (- new-base log-base)) :log-base new-base))
      new-base)))
