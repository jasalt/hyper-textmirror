(ns hpm.collab.delivery-test
  (:require [clojure.test :refer [deftest is testing]]
            [hpm.collab.authority :as a]
            [hpm.collab.authority-test :as at]
            [hpm.collab.delivery :as d]))

(defn typed [doc pos s] (a/submit! doc (at/req doc {:steps [(at/insert-step pos s)]})))

(deftest hello-pins-a-boot-snapshot
  (let [doc (at/fresh) _ (typed doc 6 "!")
        tab (d/hello {} doc "i1")]
    (is (= "i1" (:instance tab)))
    (is (= (:epoch (a/snapshot doc)) (:epoch tab)))
    (is (= 1 (:ack tab)))
    (is (= 1 (get-in tab [:boot :version])))
    (is (= (:doc (a/snapshot doc)) (get-in tab [:boot :doc])))
    (is (= {} (:outcomes tab)))))

(deftest hello-from-a-new-instance-replaces-the-old-state
  (let [doc (at/fresh) tab (-> {} (d/hello doc "old") (d/hello doc "new"))]
    (is (= "new" (:instance tab)))))

(deftest feed-before-hello-is-empty
  (is (nil? (d/feed (at/fresh) {}))))

(deftest feed-carries-boot-then-steps
  (let [doc (at/fresh) tab (d/hello {} doc "i1")]
    (typed doc 6 "a") (typed doc 7 "b")
    (let [f (d/feed doc tab)]
      (is (= "i1" (:instance f)))
      (is (= 0 (get-in f [:boot :version])) "boot stays pinned at the hello version")
      (is (= 0 (:from f)))
      (is (= 2 (:to f)))
      (is (= 2 (count (:steps f))))
      (is (= 2 (count (:client-ids f))))
      (is (not (:gap f))))))

(deftest ack-is-bounded-monotonic-and-instance-bound
  (let [doc (at/fresh) tab (d/hello {} doc "i1")
        _ (typed doc 6 "a") _ (typed doc 7 "b")
        epoch (:epoch tab)
        ack (fn [t m] (d/ack t doc (merge {:instance "i1" :epoch epoch :outcome-ids []} m)))]
    (testing "advances"
      (is (= 2 (:ack (ack tab {:version 2})))))
    (testing "never beyond the head"
      (is (= tab (ack tab {:version 3}))))
    (testing "never backwards"
      (let [t2 (ack tab {:version 2})]
        (is (= t2 (ack t2 {:version 1})))))
    (testing "wrong instance or epoch is ignored"
      (is (= tab (ack tab {:version 2 :instance "other"})))
      (is (= tab (ack tab {:version 2 :epoch "other"}))))
    (testing "boot stays pinned until the first valid ack, then clears"
      (is (some? (:boot tab)))
      (is (nil? (:boot (ack tab {:version 2}))))
      (is (nil? (:boot (ack tab {:version 0})))
          "hello sets ack to the boot version, so acking it clears the boot"))
    (testing "a boot taken at version 2: acks below it are ignored, at or past it clear it"
      (let [t (d/hello {} doc "i2")
            ack2 (fn [v] (d/ack t doc {:instance "i2" :epoch epoch :version v :outcome-ids []}))]
        (typed doc 8 "c")
        (is (= t (ack2 1)) "below the pinned boot version: ignored, boot stays")
        (is (nil? (:boot (ack2 2))))
        (is (nil? (:boot (ack2 3))))))))

(deftest submit-stores-outcome-until-acknowledged
  (let [doc (at/fresh) tab (d/hello {} doc "i1")
        [tab out] (d/submit tab doc {:request-id "r1" :instance "i1" :user "u"
                                     :epoch (:epoch tab) :version 0
                                     :steps [(at/insert-step 6 "x")]})]
    (is (= "accepted" (:status out)))
    (is (= out (get-in tab [:outcomes "r1"])))
    (is (= out (get-in (d/feed doc tab) [:outcomes "r1"])))
    (let [tab (d/ack tab doc {:instance "i1" :epoch (:epoch tab) :version 1 :outcome-ids ["r1"]})]
      (is (empty? (:outcomes tab))))))

(deftest submit-from-another-instance-never-reaches-the-authority
  (let [doc (at/fresh) tab (d/hello {} doc "i1")
        [tab out] (d/submit tab doc {:request-id "r1" :instance "intruder" :user "u"
                                     :epoch (:epoch tab) :version 0
                                     :steps [(at/insert-step 6 "x")]})]
    (is (= "wrong-instance" (:status out)))
    (is (= 0 (:version (a/snapshot doc))))))

(deftest outcomes-not-yet-acked-survive-further-feeds
  (let [doc (at/fresh) tab (d/hello {} doc "i1")
        [tab _] (d/submit tab doc {:request-id "r1" :instance "i1" :user "u" :epoch (:epoch tab)
                                   :version 0 :steps [(at/insert-step 6 "x")]})]
    (typed doc 1 "y")
    (is (contains? (:outcomes (d/feed doc tab)) "r1"))))

(deftest feed-flags-gaps-and-epoch-changes
  (let [doc (at/fresh) tab (d/hello {} doc "i1")]
    (typed doc 6 "a") (typed doc 7 "b")
    (a/compact! doc 2)
    (let [tab (d/ack tab doc {:instance "i1" :epoch (:epoch tab) :version 0 :outcome-ids []})
          f (d/feed doc tab)]
      (is (= :truncated (:gap f)))
      (is (empty? (:steps f))))
    (testing "an epoch change is surfaced so the client recovers"
      (let [other (at/fresh)
            f (d/feed other tab)]
        (is (= (:epoch (a/snapshot other)) (:epoch f)))
        (is (not= (:epoch tab) (:epoch f)))
        (is (true? (:epoch-changed f)))))))

(deftest resync-behaves-like-hello
  (let [doc (at/fresh) tab (d/hello {} doc "i1")]
    (typed doc 6 "a")
    (let [t2 (d/resync tab doc "i1")]
      (is (= 1 (get-in t2 [:boot :version])))
      (is (= 1 (:ack t2))))
    (testing "resync from an unknown instance is ignored"
      (is (= tab (d/resync tab doc "other"))))))
