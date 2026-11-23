(ns hpm.collab.delivery
  "Per-tab delivery state for one document, as pure functions.

  The tab state (stored at `(h/tab-cursor [:pm doc-id])`) records only what this
  editor instance has been sent and has confirmed:

    {:instance \"uuid\" :epoch \"uuid\" :ack 40
     :boot {:version 38 :doc {...}} :outcomes {\"req-id\" {...}}}

  It is not the document: the authority (`hpm.collab.authority`) owns that. Every
  function takes the current tab map and returns a new one, so they are testable
  without a running server and can be used inside `swap!` on a cursor.

  The feed is a pure function of authority state and tab state. It describes
  everything the client still needs, so renders that Hyper coalesces or drops lose
  nothing."
  (:require [hpm.collab.authority :as a]))

(defn hello
  "Start (or restart) delivery for `instance`: pin a boot snapshot at the current
  version. A new instance replaces whatever the tab held before."
  [_tab doc instance]
  (let [{:keys [epoch version] :as snap} (a/snapshot doc)]
    {:instance instance
     :epoch epoch
     :ack version
     :boot {:version version :doc (:doc snap)}
     :outcomes {}}))

(defn resync
  "Like `hello`, for gaps, epoch changes and truncated logs. Only the instance the
  tab belongs to may resync; outcomes already stored are dropped with the old boot
  because the client rebuilds from the new one."
  [tab doc instance]
  (if (and (:instance tab) (= instance (:instance tab)))
    (hello tab doc instance)
    tab))

(defn ack
  "The instance reports it has applied `version` and handled `outcome-ids`.
  Ignored unless instance and epoch match and `current ack <= version <= head`,
  so a stale, duplicated or forged ack can never move delivery backwards or
  past what exists."
  [tab doc {:keys [instance epoch version outcome-ids]}]
  (let [snap (a/snapshot doc)]
    (if (and (:instance tab)
             (= instance (:instance tab))
             (= epoch (:epoch tab))
             (= epoch (:epoch snap))
             (integer? version)
             (<= (:ack tab) version (:version snap)))
      (cond-> (-> tab
                  (assoc :ack version)
                  (update :outcomes #(apply dissoc % outcome-ids)))
        (and (:boot tab) (>= version (get-in tab [:boot :version]))) (dissoc :boot))
      tab)))

(defn submit
  "Hand a request to the authority and keep its outcome in the tab until the client
  acknowledges it. Returns [tab' outcome]. A request that names a different
  instance than the tab's never reaches the authority."
  [tab doc {:keys [request-id instance] :as request}]
  (let [outcome (if (and (:instance tab) (= instance (:instance tab)))
                  (a/submit! doc request)
                  {:request-id request-id :status "wrong-instance"})]
    [(assoc-in tab [:outcomes request-id] outcome) outcome]))

(defn feed
  "What the editor with this tab state should render, or nil before `hello`.

  `:from` is the boot version while a boot is pending, else the acked version;
  `:steps` are the steps from there to the head. `:gap` is set when those steps
  are no longer available (:truncated) or make no sense (:future); then the client
  must resync. `:epoch-changed` is set when the document was replaced."
  [doc tab]
  (when (:instance tab)
    (let [snap (a/snapshot doc)
          from (if-let [b (:boot tab)] (:version b) (:ack tab))
          changed? (not= (:epoch tab) (:epoch snap))
          {:keys [steps client-ids gap to]} (a/steps-since doc from)]
      (cond-> {:instance (:instance tab)
               :epoch (:epoch snap)
               :from from
               :to to
               :steps steps
               :client-ids client-ids
               :outcomes (:outcomes tab)}
        (:boot tab) (assoc :boot (:boot tab))
        gap (assoc :gap gap)
        changed? (assoc :epoch-changed true)))))
