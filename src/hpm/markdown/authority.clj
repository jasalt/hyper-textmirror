(ns hpm.markdown.authority
  "Independent Markdown text authority. Stale submissions are rebased by clients.
  Version counts CodeMirror updates, not HTTP batches."
  (:require [hpm.markdown.changes :as changes]))

(defn new-document [{:keys [text epoch authorize max-size max-requests]
                     :or {text "" max-size 5000000 max-requests 1000}}]
  (when-not (and (string? text) (<= (count text) max-size) (not (re-find #"\r" text)))
    (throw (ex-info "Expected LF-normalized text within size limit" {})))
  (atom {:epoch (or epoch (str (random-uuid))) :version 0 :text text
         :log-base 0 :log [] :requests {} :request-order clojure.lang.PersistentQueue/EMPTY
         :authorize authorize :max-size max-size :max-requests max-requests}))

(defn head [document] (select-keys @document [:epoch :version]))

(defn snapshot [document] (select-keys @document [:epoch :version :text :log-base]))

(defn updates-since [document version]
  (let [{:keys [epoch log log-base] current :version} @document]
    (cond-> {:epoch epoch :from version :to current :updates []}
      (< version log-base) (assoc :gap :truncated)
      (> version current) (assoc :gap :future)
      (<= log-base version current) (assoc :updates (subvec log (- version log-base))))))

(defn- apply-updates [state instance updates]
  (when-not (and (vector? updates) (<= 1 (count updates) 1000))
    (throw (ex-info "Expected 1..1000 updates" {})))
  (reduce (fn [{:keys [text entries]} update]
            (when-not (and (map? update) (= #{:changes :clientID} (set (keys update)))
                           (= instance (:clientID update)))
              (throw (ex-info "Invalid update or client identity" {})))
            (let [text (changes/apply-changes text (:changes update))]
              (when (> (count text) (:max-size state))
                (throw (ex-info "Document too large" {})))
              {:text text :entries (conj entries update)}))
          {:text (:text state) :entries []} updates))

(defn- remember [state id request outcome]
  (loop [s (-> state (assoc-in [:requests id] {:request request :outcome outcome})
               (update :request-order conj id))]
    (if (> (count (:requests s)) (:max-requests s))
      (recur (-> s (update :requests dissoc (peek (:request-order s))) (update :request-order pop)))
      s)))

(defn submit! [document {:keys [request-id instance user epoch version updates] :as payload}]
  (locking document
    (let [state @document
          request (select-keys payload [:request-id :instance :user :epoch :version :updates])
          known (get-in state [:requests request-id])
          base {:request-id request-id :current (:version state)}]
      (cond
        (and (:authorize state) (not ((:authorize state) user (head document)))) (assoc base :status "forbidden")
        (not (and (string? request-id) (<= 1 (count request-id) 100)
                  (string? instance) (<= 1 (count instance) 100) (integer? version) (<= 0 version)))
        (assoc base :status "invalid")
        known (if (= request (:request known)) (:outcome known) (assoc base :status "conflict"))
        (not= epoch (:epoch state)) (assoc base :status "wrong-epoch")
        :else
        (let [result (when (= version (:version state))
                       (try (apply-updates state instance updates)
                            (catch Exception e {:error (ex-message e)})))
              outcome (cond
                        (nil? result) (assoc base :status "stale")
                        (:error result) (assoc base :status "invalid" :reason (:error result))
                        :else (assoc base :status "accepted" :from version
                                     :to (+ version (count updates)) :current (+ version (count updates))))
              next-state (if (= "accepted" (:status outcome))
                           (-> state (assoc :text (:text result) :version (:to outcome))
                               (update :log into (:entries result))) state)]
          (reset! document (remember next-state request-id request outcome))
          outcome)))))

(defn compact! [document new-base]
  (locking document
    (let [{:keys [log-base version log] :as state} @document]
      (when-not (<= log-base new-base version) (throw (ex-info "Invalid log base" {})))
      (reset! document (assoc state :log-base new-base :log (subvec log (- new-base log-base)))))))

(defn advance-cursor [document cursor]
  (let [{:keys [epoch version text]} @document
        result (updates-since document (:version cursor))]
    (when (and (= epoch (:epoch cursor)) (not (:gap result)))
      (let [position (fn [pos]
                       (try (when (<= 0 pos (if-let [first-update (first (:updates result))]
                                             (reduce + (map :length (changes/sections (:changes first-update))))
                                             (count text)))
                              (max 0 (min (count text)
                                          (reduce #(changes/map-pos (:changes %2) %1) pos (:updates result)))))
                            (catch Exception _ nil)))
            anchor (position (:anchor cursor)) head (position (:head cursor))]
        (when (and anchor head) (assoc cursor :version version :anchor anchor :head head))))))
