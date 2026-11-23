(ns hpm.collab.cursors
  "Ephemeral cursors, kept at the authority head. Never part of the step log."
  (:require [hpm.collab.authority :as a]
            [pm.transform :as t]
            [pm.model.fragment :as fragment]
            [pm.transform.map :as m]))

(defn- advance [d cursor]
  (let [{:keys [epoch version schema node]} @d
        r (a/steps-since d (:version cursor))]
    (when (and (= epoch (:epoch cursor)) (not (:gap r)))
      (let [mapping (m/mapping (mapv #(t/get-map (t/step-from-json schema %)) (:steps r)))
            limit (fragment/size (:content node))
            pos #(max 0 (min limit (m/map-pos mapping % 1)))]
        (assoc cursor :version version :anchor (pos (:anchor cursor)) :head (pos (:head cursor)))))))

(defn create-store
  [document & [{:keys [clock ttl advance-cursor] :or {clock #(System/currentTimeMillis) ttl 30000
                                                   advance-cursor advance}}]]
  (let [state (atom (assoc (a/head document) :peers {}))
        key (Object.)
        store {:document document :state state :clock clock :ttl ttl :key key :advance advance-cursor}]
    (add-watch document key
               (fn [_ _ old new]
                 (when (not= (select-keys old [:epoch :version]) (select-keys new [:epoch :version]))
                   (swap! state
                          (fn [s]
                            (assoc (a/head document) :peers
                                   (into {} (keep (fn [[id p]] (when-let [p (advance-cursor document p)] [id p]))
                                         (:peers s)))))))))
    store))

(defn update!
  [{:keys [document state clock advance] :as store} user {:keys [instance epoch version anchor head hidden]}]
  (locking document
    (cond
      (not (and (string? instance) (<= 1 (count instance) 100))) {:status "invalid"}
      hidden (do (swap! state update :peers dissoc instance) {:status "accepted"})
      (not (and (= epoch (:epoch @document)) (integer? version)
                (<= (:log-base @document) version (:version @document))
                (integer? anchor) (integer? head) (<= 0 anchor 5000000) (<= 0 head 5000000)))
      {:status "invalid"}
      (and (not (contains? (:peers @state) instance)) (>= (count (:peers @state)) 100)) {:status "full"}
      :else
      (let [colors ["#be185d" "#0369a1" "#15803d" "#7e22ce" "#c2410c"]
            cursor (advance document {:epoch epoch :version version :anchor anchor :head head
                                      :user (str (or user "Anonymous"))
                                      :color (nth colors (mod (hash instance) (count colors)))
                                      :seen-at (clock)})]
        (if cursor
          (do (swap! state assoc-in [:peers instance] cursor) {:status "accepted"})
          {:status "invalid"})))))

(defn expire! [{:keys [document state clock ttl]}]
  (locking document
    (let [cutoff (- (clock) ttl)
          s @state
          peers (into {} (filter (fn [[_ p]] (> (:seen-at p) cutoff))) (:peers s))]
      (when (not= peers (:peers s)) (reset! state (assoc s :peers peers))))))

(defn snapshot [{:keys [state]}] @state)

(defn dispose! [{:keys [document key]}] (remove-watch document key))
