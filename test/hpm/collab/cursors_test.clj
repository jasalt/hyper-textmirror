(ns hpm.collab.cursors-test
  (:require [clojure.test :refer [deftest is]]
            [hpm.collab.authority :as a]
            [hpm.collab.authority-test :as at]
            [hpm.collab.cursors :as c]))

(deftest versioned-cursors-map-and-expire
  (let [d (at/fresh) now (atom 1000) store (c/create-store d {:clock #(deref now)})
        payload (merge (a/head d) {:instance "tab" :anchor 3 :head 5})]
    (try
      (is (= "accepted" (:status (c/update! store "server-user" (assoc payload :user "forged" :color "red")))))
      (is (= "server-user" (get-in (c/snapshot store) [:peers "tab" :user])))
      (a/submit! d (at/req d {:steps [(at/insert-step 1 "XX")]}))
      (is (= [1 5 7] ((juxt :version :anchor :head) (get-in (c/snapshot store) [:peers "tab"]))))
      (is (= "accepted" (:status (c/update! store "u" (assoc payload :instance "lagged")))))
      (is (= 5 (get-in (c/snapshot store) [:peers "lagged" :anchor])))
      (doseq [p [(assoc payload :epoch "wrong") (assoc payload :version 99)
                 (assoc payload :anchor -1) (assoc payload :head 1.5)]]
        (is (= "invalid" (:status (c/update! store "u" p)))))
      (a/compact! d 1)
      (is (= "invalid" (:status (c/update! store "u" payload))))
      (swap! now + 31000)
      (c/expire! store)
      (is (empty? (:peers (c/snapshot store))))
      (c/update! store "u" (merge (a/head d) {:instance "new" :anchor 2 :head 2}))
      (c/update! store "u" {:instance "new" :hidden true})
      (is (empty? (:peers (c/snapshot store))))
      (swap! d assoc :epoch "reset")
      (is (= "reset" (:epoch (c/snapshot store))))
      (is (empty? (:peers (c/snapshot store))))
      (finally (c/dispose! store)))))

(deftest deletion-clamps-and-epoch-change-clears-live-cursors
  (let [d (at/fresh) s (c/create-store d)]
    (try
      (c/update! s "u" (merge (a/head d) {:instance "a" :anchor 999 :head 999}))
      (is (< (get-in (c/snapshot s) [:peers "a" :head]) 999))
      (c/update! s "u" (merge (a/head d) {:instance "a" :anchor 2 :head 4}))
      (a/submit! d (at/req d {:steps [{:stepType "replace" :from 1 :to 6}]}))
      (is (= [1 1] ((juxt :anchor :head) (get-in (c/snapshot s) [:peers "a"]))))
      (swap! d assoc :epoch "new")
      (is (empty? (:peers (c/snapshot s))))
      (finally (c/dispose! s)))))
