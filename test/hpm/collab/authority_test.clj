(ns hpm.collab.authority-test
  (:require [clojure.test :refer [deftest is testing are]]
            [hpm.collab.authority :as a]))

(def doc0
  {:type "doc"
   :content [{:type "paragraph" :content [{:type "text" :text "hello"}]}
             {:type "heading" :attrs {:level 1} :content [{:type "text" :text "title"}]}]})

(defn insert-step [pos text]
  {:stepType "replace" :from pos :to pos
   :slice {:content [{:type "text" :text text}]}})

(defn fresh [& [opts]] (a/new-document (merge {:doc doc0} opts)))

(defn req
  "A request against the document's current state unless overridden."
  [d & [overrides]]
  (let [s (a/snapshot d)]
    (merge {:request-id (str (random-uuid)) :instance "i1" :user "u1"
            :epoch (:epoch s) :version (:version s)
            :steps [(insert-step 6 "!")]}
           overrides)))

(deftest new-document-starts-valid
  (let [s (a/snapshot (fresh))]
    (is (= 0 (:version s)))
    (is (= doc0 (:doc s)))
    (is (string? (:epoch s)))
    (is (= 0 (:log-base s))))
  (testing "an invalid starting document is refused"
    (is (thrown? clojure.lang.ExceptionInfo
                 (a/new-document {:doc {:type "doc" :content [{:type "text" :text "bare"}]}})))))

(deftest accepted-submit-advances-version-and-logs-steps
  (let [d (fresh) out (a/submit! d (req d))]
    (is (= "accepted" (:status out)))
    (is (= 0 (:from out)))
    (is (= 1 (:to out)))
    (is (= 1 (:version (a/snapshot d))))
    (is (= "hello!" (get-in (a/snapshot d) [:doc :content 0 :content 0 :text])))
    (let [{:keys [steps client-ids]} (a/steps-since d 0)]
      (is (= [(insert-step 6 "!")] steps))
      (is (= ["i1"] client-ids)))))

(deftest two-submits-at-the-same-base-give-one-accepted-one-stale
  (let [d (fresh) base (a/snapshot d)
        r1 (req d {:instance "a" :steps [(insert-step 6 "A")]})
        r2 (req d {:instance "b" :steps [(insert-step 6 "B")]})
        o1 (a/submit! d r1) o2 (a/submit! d r2)]
    (is (= "accepted" (:status o1)))
    (is (= "stale" (:status o2)))
    (is (= 1 (:current o2)))
    (is (= 1 (:version (a/snapshot d))))
    (is (= 0 (:version base)))))

(deftest one-bad-step-rejects-the-whole-batch
  (let [d (fresh) before (a/snapshot d)]
    (are [steps reason-re]
         (let [out (a/submit! d (req d {:steps steps}))]
           (and (= "invalid" (:status out))
                (re-find reason-re (:reason out))
                (= before (a/snapshot d))))
      [(insert-step 6 "ok") (insert-step 99999 "x")] #"out of range"
      [(insert-step 6 "ok") {:stepType "evil"}] #"No step type evil"
      [(insert-step 6 "ok")
       {:stepType "replace" :from 1 :to 1 :slice {:content [{:type "script"}]}}] #"Unknown node type: script"
      [(insert-step 6 "ok") {:stepType "replace" :from 0 :to 16}] #"Invalid content"
      ;; ends inside the heading: depths do not line up
      [(insert-step 6 "ok") {:stepType "replace" :from 0 :to 14}] #"Inconsistent open depths"
      [{:stepType "replace" :from 1.5 :to 2}] #"Invalid input"
      [] #"(?i)no steps")))

(deftest attribute-values-are-validated
  (let [d (fresh)]
    (is (re-find #"Expected value of type number for attribute level"
                 (:reason (a/submit! d (req d {:steps [{:stepType "attr" :pos 7 :attr "level" :value "x"}]})))))))

(deftest attr-steps-on-unknown-attributes-are-rejected
  ;; Upstream silently accepts these. The authority must not.
  (let [d (fresh)]
    (testing "attr on a node that has no such attribute"
      (let [out (a/submit! d (req d {:steps [{:stepType "attr" :pos 0 :attr "onclick" :value "x"}]}))]
        (is (= "invalid" (:status out)))
        (is (re-find #"(?i)unknown attribute onclick" (:reason out)))))
    (testing "docAttr on a doc type without that attribute"
      (let [out (a/submit! d (req d {:steps [{:stepType "docAttr" :attr "evil" :value 1}]}))]
        (is (= "invalid" (:status out)))
        (is (re-find #"(?i)unknown attribute evil" (:reason out)))))
    (testing "a real attribute is fine"
      (is (= "accepted" (:status (a/submit! d (req d {:steps [{:stepType "attr" :pos 7 :attr "level" :value 2}]}))))))
    (testing "document unchanged by the rejected ones"
      (is (= 1 (:version (a/snapshot d)))))))

(deftest retry-with-same-id-returns-original-outcome
  (let [d (fresh) r (req d) o1 (a/submit! d r)]
    (is (= "accepted" (:status o1)))
    (testing "even after the document moved on"
      (a/submit! d (req d {:steps [(insert-step 1 "z")]}))
      (is (= 2 (:version (a/snapshot d))))
      (is (= o1 (a/submit! d r)))
      (is (= 2 (:version (a/snapshot d))) "the retry did not apply twice"))))

(deftest same-id-with-different-payload-conflicts
  (let [d (fresh) r (req d)]
    (a/submit! d r)
    (is (= "conflict" (:status (a/submit! d (assoc r :steps [(insert-step 1 "different")])))))
    (is (= "conflict" (:status (a/submit! d (assoc r :user "someone-else")))))
    (is (= 1 (:version (a/snapshot d))))))

(deftest payload-digest-ignores-map-ordering
  (let [d (fresh) step-a {:stepType "replace" :from 6 :to 6 :slice {:content [{:type "text" :text "!"}]}}
        step-b (into (array-map) (reverse (seq step-a)))
        r (req d {:steps [step-a]})
        o (a/submit! d r)]
    (is (= o (a/submit! d (assoc r :steps [step-b]))))))

(deftest wrong-epoch-and-forbidden
  (let [d (fresh {:authorize (fn [user _doc] (= user "u1"))})]
    (is (= "wrong-epoch" (:status (a/submit! d (req d {:epoch "other"})))))
    (is (= "forbidden" (:status (a/submit! d (req d {:user "mallory"})))))
    (is (= 0 (:version (a/snapshot d))))
    (is (= "accepted" (:status (a/submit! d (req d)))))))

(deftest rejections-are-remembered-for-retries
  (let [d (fresh) r (req d {:steps [{:stepType "evil"}]}) o (a/submit! d r)]
    (is (= "invalid" (:status o)))
    (is (= o (a/submit! d r)))))

(deftest limits
  (let [d (fresh {:max-steps 2 :max-doc-size 40})]
    (is (re-find #"(?i)too many steps"
                 (:reason (a/submit! d (req d {:steps (repeat 3 (insert-step 6 "a"))})))))
    (is (re-find #"(?i)document too large"
                 (:reason (a/submit! d (req d {:steps [(insert-step 6 (apply str (repeat 60 "x")))]})))))
    (is (= 0 (:version (a/snapshot d))))))

(deftest steps-since
  (let [d (fresh)]
    (dotimes [i 3] (a/submit! d (req d {:steps [(insert-step 1 (str i))]})))
    (is (= 3 (count (:steps (a/steps-since d 0)))))
    (is (= 1 (count (:steps (a/steps-since d 2)))))
    (is (= {:steps [] :client-ids []} (select-keys (a/steps-since d 3) [:steps :client-ids])))
    (is (= :future (:gap (a/steps-since d 4))) "asking beyond the head is not a log gap")
    (testing "compaction drops old steps and forces a resync"
      (a/compact! d 2)
      (is (= 2 (:log-base (a/snapshot d))))
      (is (= :truncated (:gap (a/steps-since d 1))))
      (is (= 1 (count (:steps (a/steps-since d 2))))))))

(deftest request-table-is-bounded
  (let [d (fresh {:max-requests 5}) first-req (req d)]
    (a/submit! d first-req)
    (dotimes [_ 10] (a/submit! d (req d {:steps [(insert-step 1 "x")]})))
    (is (<= (count (:requests @d)) 5))))

(deftest concurrent-submits-never-interleave
  (let [d (fresh) base (a/snapshot d) n 32
        start (promise)
        futs (doall (for [i (range n)]
                      (future @start
                              (a/submit! d {:request-id (str "r" i) :instance (str "i" i) :user "u"
                                            :epoch (:epoch base) :version 0
                                            :steps [(insert-step 6 (str i))]}))))]
    (deliver start true)
    (let [outs (mapv deref futs)]
      (is (= 1 (count (filter #(= "accepted" (:status %)) outs))))
      (is (= (dec n) (count (filter #(= "stale" (:status %)) outs))))
      (is (= 1 (:version (a/snapshot d)))))))

(deftest concurrent-rebased-writers-serialize
  (let [d (fresh) n 24
        futs (doall (for [i (range n)]
                      (future
                        (loop [tries 0]
                          (let [s (a/snapshot d)
                                out (a/submit! d {:request-id (str (random-uuid)) :instance (str "i" i) :user "u"
                                                  :epoch (:epoch s) :version (:version s)
                                                  :steps [(insert-step 1 "x")]})]
                            (if (and (= "stale" (:status out)) (< tries 1000))
                              (recur (inc tries))
                              out))))))]
    (is (every? #(= "accepted" (:status %)) (map deref futs)))
    (let [s (a/snapshot d)]
      (is (= n (:version s)))
      (is (= (+ 5 n) (count (get-in s [:doc :content 0 :content 0 :text])))))))

(deftest watchers-only-see-committed-state
  (let [d (fresh) seen (atom [])]
    (add-watch d ::w (fn [_ _ _ new] (swap! seen conj (:version new))))
    (a/submit! d (req d {:steps [{:stepType "evil"}]}))
    (a/submit! d (req d))
    (is (every? #(<= % 1) @seen))
    (is (= 1 (:version (a/snapshot d))))))
